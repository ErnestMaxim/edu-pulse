package ingeststatic.chunk;

import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.ai.tokenizer.TokenCountEstimator;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Packs blocks into chunks of at most {@code size} tokens, with an overlap of up to {@code overlap} tokens.
 *
 * <p>Rules, in order of priority:
 * <ol>
 *   <li>A chunk never exceeds {@code size} tokens, overlap included.</li>
 *   <li>Blocks are kept whole when they fit. A paragraph that does not fit is split between sentences
 *       (between words only for a single over-long sentence). A table is split only between rows.</li>
 *   <li>A heading is never the last thing in a chunk: it moves to the next chunk with the text it
 *       introduces. A new chunk starts at a heading once the current chunk is at least half full, so
 *       articles and sections tend to start their own chunk.</li>
 *   <li>Every chunk after the first starts with the overlap: an exact suffix of the previous chunk's text,
 *       starting at a sentence when possible. Neighbour stitching (S4-T2) relies on this being exact.</li>
 *   <li>A last chunk smaller than {@code minTokens} is merged into the previous one when it fits.</li>
 * </ol>
 */
public class StructureAwareChunker {

    private static final String BLOCK_SEP = "\n\n";
    private static final String ROW_SEP = "\n";
    private static final String PIECE_SEP = " ";
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?;])\\s+(?=[\\p{Lu}(„\"«])");
    private static final int MAX_HEADING_IN_PATH = 80;

    private final int size;
    private final int overlap;
    private final int minTokens;
    private final TokenCountEstimator tokens;

    public StructureAwareChunker(int size, int overlap, int minTokens) {
        this(size, overlap, minTokens, new JTokkitTokenCountEstimator());
    }

    public StructureAwareChunker(int size, int overlap, int minTokens, TokenCountEstimator tokens) {
        if (size <= 0 || overlap < 0 || overlap >= size) {
            throw new IllegalArgumentException("Need 0 <= overlap < size, got size=" + size + " overlap=" + overlap);
        }
        this.size = size;
        this.overlap = overlap;
        this.minTokens = minTokens;
        this.tokens = tokens;
    }

    /** A piece of text that is never split further. */
    private record Unit(String text, String sepBefore, boolean heading, int page, int pageEnd, String path,
                        int tokens) {
    }

    public List<Chunk> chunk(List<Block> blocks) {
        List<Unit> units = toUnits(blocks);
        List<Chunk> chunks = new ArrayList<>();

        List<Unit> current = new ArrayList<>();
        String overlapText = "";
        int overlapTokens = 0;
        int overlapPage = 0;
        int currentTokens = 0;

        for (Unit u : units) {
            boolean hasContent = !current.isEmpty();
            boolean fullEnoughForHeading = u.heading() && hasContent && overlapTokens + currentTokens >= size / 2;
            boolean overflows = hasContent && overlapTokens + currentTokens + u.tokens() + 1 > size;
            if (fullEnoughForHeading || overflows) {
                List<Unit> carried = popTrailingHeadings(current);
                if (current.isEmpty()) {
                    // The chunk held only headings: keep them, they will be followed by u.
                    current.addAll(carried);
                    carried.clear();
                }
                if (!current.isEmpty()) {
                    Chunk c = build(chunks.size(), overlapText, overlapPage, current);
                    chunks.add(c);
                    overlapText = overlapTail(c.text());
                    overlapTokens = overlapText.isEmpty() ? 0 : tokens.estimate(overlapText) + 1;
                    overlapPage = c.pageEnd();
                    current = new ArrayList<>(carried);
                    currentTokens = sumTokens(current);
                }
            }
            current.add(u);
            currentTokens += u.tokens() + 1;
        }
        if (!current.isEmpty()) {
            Chunk last = build(chunks.size(), overlapText, overlapPage, current);
            if (!chunks.isEmpty() && last.tokens() < minTokens) {
                Chunk prev = chunks.getLast();
                String rest = last.text().substring(last.overlapChars()).stripLeading();
                String merged = prev.text() + BLOCK_SEP + rest;
                int mergedTokens = tokens.estimate(merged);
                if (mergedTokens <= size) {
                    chunks.set(chunks.size() - 1, new Chunk(prev.index(), merged, prev.page(),
                            Math.max(prev.pageEnd(), last.pageEnd()), prev.sectionPath(), mergedTokens,
                            prev.overlapChars()));
                    return chunks;
                }
            }
            chunks.add(last);
        }
        return chunks;
    }

    private Chunk build(int index, String overlapText, int overlapPage, List<Unit> units) {
        StringBuilder text = new StringBuilder(overlapText);
        for (Unit u : units) {
            if (!text.isEmpty()) {
                text.append(u.sepBefore());
            }
            text.append(u.text());
        }
        int page = units.getFirst().page();
        int pageEnd = units.stream().mapToInt(Unit::pageEnd).max().orElse(page);
        if (!overlapText.isEmpty()) {
            page = Math.min(page, overlapPage);
        }
        String s = text.toString();
        return new Chunk(index, s, page, pageEnd, units.getFirst().path(), tokens.estimate(s), overlapText.length());
    }

    private static List<Unit> popTrailingHeadings(List<Unit> current) {
        List<Unit> carried = new ArrayList<>();
        while (!current.isEmpty() && current.getLast().heading()) {
            carried.addFirst(current.removeLast());
        }
        return carried;
    }

    private static int sumTokens(List<Unit> units) {
        return units.stream().mapToInt(u -> u.tokens() + 1).sum();
    }

    // ---------------------------------------------------------------- overlap

    /**
     * The longest suffix of {@code text} of at most {@code overlap} tokens that starts at a sentence; if
     * that is shorter than half the overlap, the longest such suffix that starts at a word instead.
     */
    String overlapTail(String text) {
        if (overlap == 0) {
            return "";
        }
        String best = "";
        var m = SENTENCE_END.matcher(text);
        List<Integer> sentenceStarts = new ArrayList<>();
        while (m.find()) {
            sentenceStarts.add(m.end());
        }
        for (int i = sentenceStarts.size() - 1; i >= 0; i--) {
            String candidate = text.substring(sentenceStarts.get(i));
            if (tokens.estimate(candidate) > overlap) {
                break;
            }
            best = candidate;
        }
        if (tokens.estimate(best) >= overlap / 2) {
            return best;
        }
        String wordBest = "";
        for (int i = text.length() - 1; i > 0; i--) {
            if (Character.isWhitespace(text.charAt(i - 1)) && !Character.isWhitespace(text.charAt(i))) {
                String candidate = text.substring(i);
                if (tokens.estimate(candidate) > overlap) {
                    break;
                }
                wordBest = candidate;
            }
        }
        return wordBest.length() > best.length() ? wordBest : best;
    }

    // ---------------------------------------------------------------- units

    private List<Unit> toUnits(List<Block> blocks) {
        int maxUnit = size - overlap - 2;
        List<Unit> units = new ArrayList<>();
        List<String[]> stack = new ArrayList<>(); // {level, text}
        for (Block b : blocks) {
            switch (b.type()) {
                case HEADING -> {
                    String level = String.valueOf(b.level());
                    stack.removeIf(h -> Integer.parseInt(h[0]) >= b.level());
                    stack.add(new String[] {level, shorten(b.text())});
                    addSplit(units, b.text(), BLOCK_SEP, true, b.page(), b.pageEnd(), path(stack), maxUnit);
                }
                case PARAGRAPH -> addSplit(units, b.text(), BLOCK_SEP, false, b.page(), b.pageEnd(), path(stack),
                        maxUnit);
                case TABLE -> {
                    String sep = BLOCK_SEP;
                    for (String row : b.rows()) {
                        addSplit(units, row, sep, false, b.page(), b.pageEnd(), path(stack), maxUnit);
                        sep = ROW_SEP;
                    }
                }
            }
        }
        return units;
    }

    /** Adds {@code text} as one unit, or split into sentence / word pieces of at most {@code max} tokens. */
    private void addSplit(List<Unit> units, String text, String sep, boolean heading, int page, int pageEnd,
                          String path, int max) {
        int t = tokens.estimate(text);
        if (t <= max) {
            units.add(new Unit(text, sep, heading, page, pageEnd, path, t));
            return;
        }
        List<String> pieces = new ArrayList<>();
        for (String sentence : SENTENCE_END.split(text)) {
            if (tokens.estimate(sentence) <= max) {
                pieces.add(sentence);
            } else {
                pieces.addAll(splitWords(sentence, max));
            }
        }
        // Re-pack consecutive pieces up to max.
        StringBuilder acc = new StringBuilder();
        String nextSep = sep;
        for (String piece : pieces) {
            String candidate = acc.isEmpty() ? piece : acc + PIECE_SEP + piece;
            if (!acc.isEmpty() && tokens.estimate(candidate) > max) {
                units.add(new Unit(acc.toString(), nextSep, heading, page, pageEnd, path,
                        tokens.estimate(acc.toString())));
                nextSep = PIECE_SEP;
                acc.setLength(0);
                acc.append(piece);
            } else {
                acc.setLength(0);
                acc.append(candidate);
            }
        }
        if (!acc.isEmpty()) {
            units.add(new Unit(acc.toString(), nextSep, heading, page, pageEnd, path, tokens.estimate(acc.toString())));
        }
    }

    private List<String> splitWords(String sentence, int max) {
        List<String> out = new ArrayList<>();
        StringBuilder acc = new StringBuilder();
        for (String word : sentence.split(" ")) {
            String candidate = acc.isEmpty() ? word : acc + " " + word;
            if (!acc.isEmpty() && tokens.estimate(candidate) > max) {
                out.add(acc.toString());
                acc.setLength(0);
                acc.append(word);
            } else {
                acc.setLength(0);
                acc.append(candidate);
            }
        }
        if (!acc.isEmpty()) {
            out.add(acc.toString());
        }
        return out;
    }

    private static String path(List<String[]> stack) {
        return String.join(" > ", stack.stream().map(h -> h[1]).toList());
    }

    private static String shorten(String heading) {
        String h = heading.strip();
        return h.length() <= MAX_HEADING_IN_PATH ? h : h.substring(0, MAX_HEADING_IN_PATH - 1) + "…";
    }
}
