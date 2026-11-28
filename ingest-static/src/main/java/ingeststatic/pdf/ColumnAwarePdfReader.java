package ingeststatic.pdf;

import ingeststatic.chunk.BlockParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Extracts page text in reading order, handling two-column pages, from PDFBox word positions.
 *
 * <p>Why not Spring AI's {@code PagePdfDocumentReader} / {@code ParagraphPdfDocumentReader} directly: both
 * read a page as one full-width region with a layout stripper that places every character on a 4pt grid.
 * On a two-column page (EU Official Journal, many standards) each output line then holds both columns side
 * by side, and with small fonts narrow glyphs collide on the grid and are dropped ("quality" becomes
 * "qualiy", measured on the ENQA ESG 2015 PDF). This reader uses the same PDFBox engine, but:
 * <ul>
 *   <li>takes words and their positions from {@link PDFTextStripper} (ligatures normalized, no glyph loss);</li>
 *   <li>finds a vertical gutter and reads the page as horizontal bands: a band crossed by full-width lines
 *       (titles, wide tables) as is, a band without crossings left column first, then right column;</li>
 *   <li>rebuilds each line with single spaces between words, except that a wide gap (a table cell boundary)
 *       is padded so the next word starts at a column proportional to its x position. Cells of a table
 *       therefore line up, which the block parser uses to recognise table rows;</li>
 *   <li>inserts a blank line where the vertical gap between lines indicates a new paragraph;</li>
 *   <li>removes running headers and footers.</li>
 * </ul>
 */
public class ColumnAwarePdfReader {

    /** Text of one page, after column ordering. */
    public record PageText(int pageNumber, String text) {
    }

    /** Result of reading a document. */
    public record ReadResult(List<PageText> pages, String title) {
    }

    private static final int BINS = 200;
    /** Points per output column when padding a wide gap, like Spring AI's layout stripper. */
    private static final float POINTS_PER_COLUMN = 4f;
    private static final Pattern DIGITS = Pattern.compile("\\d+");

    public ReadResult read(PDDocument document) throws IOException {
        List<List<String>> pageLines = new ArrayList<>();
        int pages = document.getNumberOfPages();
        for (int pageNumber = 1; pageNumber <= pages; pageNumber++) {
            // Text positions are relative to the visible (crop) box, origin top-left.
            var box = document.getPage(pageNumber - 1).getCropBox();
            List<Line> lines = collectLines(document, pageNumber, box.getWidth(), box.getHeight());
            List<String> out = new ArrayList<>();
            for (List<Line> region : regions(lines, 0f, box.getWidth())) {
                out.addAll(render(region));
                out.add("");
            }
            pageLines.add(out);
        }
        removeRunningHeadersAndFooters(pageLines);

        List<PageText> result = new ArrayList<>();
        for (int i = 0; i < pageLines.size(); i++) {
            String text = String.join("\n", pageLines.get(i)).replaceAll("\n{3,}", "\n\n").strip();
            result.add(new PageText(i + 1, text));
        }
        String title = document.getDocumentInformation() == null ? null
                : document.getDocumentInformation().getTitle();
        return new ReadResult(result, title == null || title.isBlank() ? null : title.strip());
    }

    // ---------------------------------------------------------------- words and lines

    /**
     * A word with its box, in display coordinates (y grows downwards).
     *
     * @param afterTab the word followed a tab character (layout of numbered headings, see renderLine)
     */
    record Word(String text, float x0, float x1, float top, float bottom, boolean afterTab) {
        float height() {
            return bottom - top;
        }
    }

    /** Words sharing a baseline, sorted by x. */
    record Line(List<Word> words) {
        float top() {
            return (float) words.stream().mapToDouble(Word::top).min().orElse(0);
        }

        float bottom() {
            return (float) words.stream().mapToDouble(Word::bottom).max().orElse(0);
        }

        float height() {
            return (float) words.stream().mapToDouble(Word::height).max().orElse(0);
        }

        boolean covers(float a, float b) {
            return words.stream().anyMatch(w -> w.x0() < b && w.x1() > a);
        }

        float widthBefore(float x) {
            return extent(words.stream().filter(w -> w.x1() <= x).toList());
        }

        float widthAfter(float x) {
            return extent(words.stream().filter(w -> w.x0() >= x).toList());
        }

        Line leftOf(float x) {
            return new Line(words.stream().filter(w -> w.x1() <= x).toList());
        }

        Line rightOf(float x) {
            return new Line(words.stream().filter(w -> w.x0() >= x).toList());
        }

        private static float extent(List<Word> ws) {
            if (ws.isEmpty()) {
                return 0;
            }
            return ws.getLast().x1() - ws.getFirst().x0();
        }
    }

    private List<Line> collectLines(PDDocument document, int pageNumber, float pageWidth, float pageHeight)
            throws IOException {
        List<Word> words = new ArrayList<>();
        // PDFTextStripper hands over runs of text. It starts a new run wherever it has to infer a space from
        // a gap with no space glyph, which is exactly what separates columns and table cells, so a run never
        // spans a column gutter. Splitting further at glyph gaps would break words: ligature glyphs report
        // narrow widths.
        PDFTextStripper stripper = new PDFTextStripper() {
            @Override
            protected void writeString(String text, List<TextPosition> positions) {
                if (text.isBlank() || positions.isEmpty()) {
                    return;
                }
                // Glyphs outside the visible page (wrap-around covers, bleed) are not part of the text.
                List<TextPosition> visible = positions.stream().filter(tp -> tp.getX() >= -1
                        && tp.getX() + tp.getWidth() <= pageWidth + 1 && tp.getY() >= -1
                        && tp.getY() <= pageHeight + 1).toList();
                if (visible.isEmpty()) {
                    return;
                }
                if (visible.size() < positions.size()) {
                    StringBuilder sb = new StringBuilder();
                    visible.forEach(tp -> sb.append(tp.getUnicode()));
                    text = sb.toString();
                    positions = visible;
                }
                float x0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, top = Float.MAX_VALUE, bottom = -Float.MAX_VALUE;
                for (TextPosition tp : positions) {
                    x0 = Math.min(x0, tp.getX());
                    x1 = Math.max(x1, tp.getX() + tp.getWidth());
                    top = Math.min(top, tp.getY() - tp.getHeight());
                    bottom = Math.max(bottom, tp.getY());
                }
                String stripped = text.strip();
                if (stripped.isEmpty()) {
                    return;
                }
                boolean tabInitial = TAB_INITIAL.matcher(stripped).find();
                String clean = normalize(stripped).replaceAll("\\s+", " ");
                if (!clean.isEmpty()) {
                    words.add(new Word(clean, x0, x1, top, bottom, tabInitial));
                }
            }
        };
        stripper.setSortByPosition(true);
        stripper.setStartPage(pageNumber);
        stripper.setEndPage(pageNumber);
        try (Writer sink = new StringWriter()) {
            stripper.writeText(document, sink);
        }

        // Group words into lines by baseline.
        words.sort(Comparator.comparingDouble(Word::bottom).thenComparingDouble(Word::x0));
        List<Line> lines = new ArrayList<>();
        List<Word> current = new ArrayList<>();
        float baseline = 0;
        float lineHeight = 0;
        for (Word w : words) {
            if (!current.isEmpty() && Math.abs(w.bottom() - baseline) > Math.max(2f, Math.min(lineHeight, w.height()) * 0.3f)) {
                lines.add(toLine(current));
                current = new ArrayList<>();
            }
            if (current.isEmpty()) {
                baseline = w.bottom();
                lineHeight = w.height();
            }
            current.add(w);
        }
        if (!current.isEmpty()) {
            lines.add(toLine(current));
        }
        return lines;
    }

    /** A run ending in a tab and a single capital: "1.1<TAB>P", followed by a run "olicy for ...". */
    private static final Pattern TAB_INITIAL = Pattern.compile("\\t\\p{Lu}$");

    /**
     * Expands ligatures (U+FB00-FB06) and turns U+FFFD, which PDFBox emits for glyphs without a Unicode
     * mapping (typically dot leaders), into a middle dot so table-of-contents leaders stay recognisable.
     */
    static String normalize(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        s.codePoints().forEach(cp -> {
            if (cp >= 0xFB00 && cp <= 0xFB06) {
                sb.append(java.text.Normalizer.normalize(new String(Character.toChars(cp)),
                        java.text.Normalizer.Form.NFKC));
            } else if (cp == 0xFFFD) {
                sb.append('·');
            } else if (cp == 0x00A0 || cp == '\t') {
                sb.append(' ');
            } else {
                sb.appendCodePoint(cp);
            }
        });
        return sb.toString();
    }

    private static Line toLine(List<Word> words) {
        List<Word> sorted = new ArrayList<>(words);
        sorted.sort(Comparator.comparingDouble(Word::x0));
        return new Line(List.copyOf(sorted));
    }

    // ---------------------------------------------------------------- column detection

    /** Groups of lines to output one after the other, in reading order. */
    List<List<Line>> regions(List<Line> lines, float x0, float width) {
        Float gutter = findGutter(lines, x0, width);
        if (gutter == null) {
            return List.of(lines);
        }
        float half = width / BINS;
        float g0 = gutter - half, g1 = gutter + half;

        List<Line> sorted = new ArrayList<>(lines);
        sorted.sort(Comparator.comparingDouble(Line::bottom));
        List<List<Line>> bands = new ArrayList<>();
        List<Boolean> crosses = new ArrayList<>();
        for (Line line : sorted) {
            boolean c = line.covers(g0, g1);
            if (bands.isEmpty() || crosses.getLast() != c) {
                bands.add(new ArrayList<>());
                crosses.add(c);
            }
            bands.getLast().add(line);
        }
        // A short two-column band between full-width bands is a gap inside a wide element (a table row).
        for (int i = 0; i < bands.size(); i++) {
            if (!crosses.get(i) && bands.get(i).size() < 3 && bands.size() > 1) {
                crosses.set(i, true);
            }
        }
        List<List<Line>> regions = new ArrayList<>();
        for (int i = 0; i < bands.size(); i++) {
            List<Line> band = new ArrayList<>(bands.get(i));
            while (i + 1 < bands.size() && crosses.get(i + 1).equals(crosses.get(i))) {
                band.addAll(bands.get(++i));
            }
            if (crosses.get(i)) {
                regions.add(band);
            } else {
                regions.add(band.stream().map(l -> l.leftOf(gutter)).filter(l -> !l.words().isEmpty()).toList());
                regions.add(band.stream().map(l -> l.rightOf(gutter)).filter(l -> !l.words().isEmpty()).toList());
            }
        }
        return regions;
    }

    /**
     * Finds the x position of a column gutter in the middle 30-70% of the page, or {@code null}. A gutter is
     * a vertical strip that at most 20% of the lines cross, while at least 40% of the lines have a text
     * segment of at least a quarter of the page width on both sides of it (tables, whose cells are narrow,
     * do not qualify).
     */
    Float findGutter(List<Line> lines, float x0, float width) {
        if (lines.size() < 6) {
            return null;
        }
        float binWidth = width / BINS;
        Float best = null;
        int bestCrossings = Integer.MAX_VALUE;
        for (int bin = (int) (BINS * 0.3); bin <= (int) (BINS * 0.7); bin++) {
            float bx0 = x0 + bin * binWidth;
            float bx1 = bx0 + binWidth;
            float centre = (bx0 + bx1) / 2f;
            int crossings = 0;
            int split = 0;
            for (Line line : lines) {
                if (line.covers(bx0, bx1)) {
                    crossings++;
                } else if (line.widthBefore(centre) >= width * 0.25f && line.widthAfter(centre) >= width * 0.25f) {
                    split++;
                }
            }
            if (crossings <= lines.size() * 0.2 && split >= lines.size() * 0.4 && crossings < bestCrossings) {
                bestCrossings = crossings;
                best = centre;
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- rendering

    /** Renders lines of one region; a blank line marks a paragraph break. */
    static List<String> render(List<Line> lines) {
        List<String> out = new ArrayList<>();
        if (lines.isEmpty()) {
            return out;
        }
        List<Line> sorted = new ArrayList<>(lines);
        sorted.sort(Comparator.comparingDouble(Line::top));
        float left = (float) sorted.stream().mapToDouble(l -> l.words().getFirst().x0()).min().orElse(0);
        // Line pitch: the usual distance between baselines. A clearly larger step starts a new paragraph.
        List<Float> steps = new ArrayList<>();
        for (int i = 1; i < sorted.size(); i++) {
            steps.add(sorted.get(i).bottom() - sorted.get(i - 1).bottom());
        }
        float pitch = steps.isEmpty() ? 0 : steps.stream().sorted().toList().get(steps.size() / 2);
        Line previous = null;
        for (Line line : sorted) {
            if (previous != null && pitch > 0 && line.bottom() - previous.bottom() > pitch * 1.4f) {
                out.add("");
            }
            out.add(renderLine(line, left));
            previous = line;
        }
        return out;
    }

    static String renderLine(Line line, float left) {
        StringBuilder sb = new StringBuilder();
        Word prev = null;
        for (Word w : line.words()) {
            if (prev != null) {
                float gap = w.x0() - prev.x1();
                if (gap > Math.max(10f, w.height() * 1.5f)) {
                    // Cell boundary: pad to a column proportional to x so cells line up across rows.
                    int column = Math.round((w.x0() - left) / POINTS_PER_COLUMN);
                    sb.append(" ".repeat(Math.max(3, column - sb.length())));
                } else if (isDetachedInitial(prev, w)) {
                    // "1.1<TAB>P olicy": headings typeset with a separately placed first capital.
                } else {
                    sb.append(' ');
                }
            }
            sb.append(w.text());
            prev = w;
        }
        return sb.toString();
    }

    /** A run ending in tab + single capital, followed by a run starting in lower case. */
    static boolean isDetachedInitial(Word initial, Word next) {
        return initial.afterTab() && Character.isLowerCase(next.text().charAt(0));
    }

    // ---------------------------------------------------------------- running headers and footers

    /** Edge positions checked for running headers and footers: first two and last two non-blank lines. */
    private static final int[] EDGE_POSITIONS = {0, 1, -1, -2};

    /**
     * Drops running headers and footers: a line at the same edge position (first, second, last or second to
     * last non-blank line) that has the same text, digits ignored, on at least half of the pages of a
     * document of three or more pages. Only those positions are touched, heading lines ("Article 4",
     * "CHAPTER II") are never removed, and a second-row line goes only together with the outer one and only
     * if it is short or carries a number, so body text that repeats is kept.
     */
    static void removeRunningHeadersAndFooters(List<List<String>> pageLines) {
        if (pageLines.size() < 3) {
            return;
        }
        Map<String, Integer> counts = new HashMap<>();
        for (List<String> lines : pageLines) {
            List<Integer> nonBlank = nonBlankIndices(lines);
            for (int pos : EDGE_POSITIONS) {
                edgeIndex(nonBlank, pos).ifPresent(i -> counts.merge(pos + "|" + signature(lines.get(i)), 1,
                        Integer::sum));
            }
        }
        int threshold = Math.max(3, (pageLines.size() + 1) / 2);
        for (List<String> lines : pageLines) {
            List<Integer> nonBlank = nonBlankIndices(lines);
            List<Integer> remove = new ArrayList<>();
            for (int pos : EDGE_POSITIONS) {
                boolean inner = pos == 1 || pos == -2;
                int outerPos = pos == 1 ? 0 : -1;
                edgeIndex(nonBlank, pos).ifPresent(i -> {
                    String line = lines.get(i);
                    boolean repeated = counts.getOrDefault(pos + "|" + signature(line), 0) >= threshold;
                    boolean heading = BlockParser.headingLevel(line.strip().replaceAll(" {2,}", " ")) > 0;
                    boolean innerOk = !inner || (edgeIndex(nonBlank, outerPos).map(remove::contains).orElse(false)
                            && (line.strip().length() <= 50 || line.chars().anyMatch(Character::isDigit)));
                    if (repeated && !heading && innerOk && !remove.contains(i)) {
                        remove.add(i);
                    }
                });
            }
            remove.stream().sorted(Comparator.reverseOrder()).forEach(i -> lines.remove((int) i));
        }
    }

    private static List<Integer> nonBlankIndices(List<String> lines) {
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (!lines.get(i).isBlank()) {
                idx.add(i);
            }
        }
        return idx;
    }

    private static Optional<Integer> edgeIndex(List<Integer> nonBlank, int pos) {
        int i = pos >= 0 ? pos : nonBlank.size() + pos;
        // Pages with fewer than four lines have no distinct header and footer positions.
        if (nonBlank.size() < 4 || i < 0 || i >= nonBlank.size()) {
            return Optional.empty();
        }
        return Optional.of(nonBlank.get(i));
    }

    private static String signature(String line) {
        return DIGITS.matcher(line.strip().replaceAll("\\s+", " ")).replaceAll("#");
    }
}
