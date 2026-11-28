package ingeststatic.chunk;

import ingeststatic.pdf.ColumnAwarePdfReader.PageText;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Turns page text into headings, paragraphs and tables. Heading patterns cover the structure of legal and
 * policy documents in English and Romanian: chapters, titles, sections, articles, annexes, standards and
 * numbered sections.
 *
 * <p>All patterns are anchored and free of nested quantifiers, so they run in linear time.
 */
public class BlockParser {

    // Level 1: chapter / title / part (numeral required) or annex (numeral optional when upper case).
    private static final Pattern LEVEL1 = Pattern.compile(
            "^(?:(?:CHAPTER|Chapter|CAPITOLUL|Capitolul|TITLE|Title|TITLUL|Titlul|PART|Part|PARTEA|Partea)"
                    + "\\s+(?:[IVXLC]{1,8}|\\d{1,3}[A-Za-z]?)"
                    + "|(?:ANNEX|ANEXA)(?:\\s+(?:NR\\.\\s*)?(?:[IVXLC]{1,8}|\\d{1,3}))?"
                    + "|(?:Annex|Anexa)\\s+(?:nr\\.\\s*)?(?:[IVXLC]{1,8}|\\d{1,3}))\\b.{0,120}$");
    // Romanian style "Art. 5. - (1) Text..." : article number and first paragraph on one line.
    private static final Pattern INLINE_ARTICLE = Pattern.compile(
            "^((?:Art\\.|Articolul|ARTICOLUL)\\s*\\d{1,4}(?:\\^?\\d{1,2})?[a-z]?\\.?)\\s*[-–—]?\\s+(\\(\\d{1,3}\\)\\s.*|\\p{Lu}.*)$");
    // Level 2: section.
    private static final Pattern LEVEL2 = Pattern.compile(
            "^(?:SECTION|Section|SECȚIUNEA|Secțiunea|SECTIUNEA|Sectiunea)\\s+(?:[IVXLC]{1,8}|\\d{1,3})\\b.{0,120}$");
    // Level 3: article / standard.
    private static final Pattern LEVEL3 = Pattern.compile(
            "^(?:Article|ARTICLE|Articolul|ARTICOLUL|Art\\.)\\s*\\d{1,4}[a-z]?\\.?(?:\\s.{0,120})?$"
                    + "|^(?:Standard|Criteriul|Criterion)\\s+\\d{1,2}(?:\\.\\d{1,2}){0,3}\\b.{0,120}$");
    // Numbered section heading: "1 Introduction", "2.3 Scope of the audit" (short, no final period).
    private static final Pattern NUMBERED = Pattern.compile(
            "^(\\d{1,2}(?:\\.\\d{1,2}){0,3})\\.?\\s+[\\p{Lu}][^.;:]{1,90}$");
    // Start of an enumerated paragraph: (1), 1., a), (a), -, •.
    private static final Pattern ENUMERATION = Pattern.compile(
            "^(?:\\(\\d{1,3}\\)|\\d{1,3}\\.\\s|\\(?[a-z]\\)\\s|[-•–▪]\\s)");
    // Table-of-contents entry: dot leaders followed by a page number. Dropped, it only repeats headings.
    private static final Pattern TOC_ENTRY = Pattern.compile("(?:[.…·_] ?){4,}\\d{1,4}$");
    // A table cell gap: three or more spaces between two non-space characters.
    private static final Pattern CELL_GAP = Pattern.compile("\\S {3,}(?=\\S)");

    /** Parses all pages of a document into blocks, in reading order. */
    public List<Block> parse(List<PageText> pages) {
        List<Block> blocks = new ArrayList<>();
        State st = new State(blocks);
        for (PageText page : pages) {
            st.page = page.pageNumber();
            String[] lines = page.text().split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                String raw = lines[i].stripTrailing();
                // The layout stripper widens gaps between wide glyphs; collapse them for everything but tables.
                String line = collapse(raw);
                if (line.isEmpty()) {
                    st.flushParagraph();
                    st.blankRun++;
                    if (st.blankRun > 1) {
                        st.flushTable();
                    }
                    continue;
                }
                st.blankRun = 0;
                if (TOC_ENTRY.matcher(line).find()) {
                    continue;
                }
                var inline = INLINE_ARTICLE.matcher(line);
                boolean inlineArticle = inline.matches() && inline.group(2).length() > 40;
                int level = inlineArticle ? 3 : headingLevel(line);
                if (level == 0 && isTableRow(raw)) {
                    st.flushParagraph();
                    st.tableRow(raw);
                    continue;
                }
                st.flushTable();
                if (inlineArticle) {
                    st.flushParagraph();
                    blocks.add(Block.heading(inline.group(1), 3, st.page));
                    st.paragraphLine(inline.group(2));
                    continue;
                }
                if (level > 0) {
                    st.flushParagraph();
                    // "Article 5" followed by a short title line: keep both in one heading.
                    String next = i + 1 < lines.length ? collapse(lines[i + 1]) : "";
                    if (level <= 3 && isHeadingTitle(line, next)) {
                        line = line + " " + next;
                        i++;
                    }
                    blocks.add(Block.heading(line, level, st.page));
                    continue;
                }
                if (ENUMERATION.matcher(line).find()) {
                    st.flushParagraph();
                }
                st.paragraphLine(line);
            }
            // A paragraph that does not end a sentence continues on the next page.
            if (st.paragraph.isEmpty() || endsSentence(st.paragraph)) {
                st.flushParagraph();
            }
            st.flushTable();
        }
        st.flushParagraph();
        st.flushTable();
        return blocks;
    }

    private static String collapse(String line) {
        return line.strip().replaceAll(" {2,}", " ");
    }

    public static int headingLevel(String line) {
        // Headings are short; a long line ending a sentence is body text that starts like a heading.
        if (line.length() > 140 || (line.split("\\s+").length > 8 && endsSentence(line))) {
            return 0;
        }
        if (LEVEL1.matcher(line).matches()) {
            return 1;
        }
        if (LEVEL2.matcher(line).matches()) {
            return 2;
        }
        if (LEVEL3.matcher(line).matches()) {
            return 3;
        }
        var m = NUMBERED.matcher(line);
        if (m.matches() && line.split("\\s+").length <= 12) {
            int depth = m.group(1).split("\\.").length;
            return Math.min(4, depth + 1);
        }
        return 0;
    }

    /**
     * The line after a heading belongs to it when it is the title of a bare heading ("Article 17" +
     * "Right to erasure") or when the heading wraps onto it ("Part 1: Standards and guidelines" +
     * "for internal quality assurance": short, starts in lower case). Neither ends a sentence.
     */
    private static boolean isHeadingTitle(String heading, String next) {
        if (next.isEmpty() || headingLevel(next) > 0 || ENUMERATION.matcher(next).find()
                || endsSentence(new StringBuilder(next))) {
            return false;
        }
        boolean headingIsBare = heading.split("\\s+").length <= 2;
        boolean wrapped = Character.isLowerCase(next.charAt(0)) && next.length() <= 80
                && !endsSentence(new StringBuilder(heading));
        return (headingIsBare && next.length() <= 100) || wrapped;
    }

    static boolean isTableRow(String rawLine) {
        String s = rawLine.strip();
        if (s.length() < 5) {
            return false;
        }
        var m = CELL_GAP.matcher(s);
        int gaps = 0;
        while (m.find()) {
            gaps++;
        }
        return gaps >= 2;
    }

    private static boolean endsSentence(CharSequence text) {
        for (int i = text.length() - 1; i >= 0; i--) {
            char c = text.charAt(i);
            if (!Character.isWhitespace(c)) {
                return c == '.' || c == '!' || c == '?' || c == ':' || c == ';' || c == ')' || c == '"' || c == '”';
            }
        }
        return true;
    }

    /** Mutable parser state. */
    private static final class State {
        final List<Block> blocks;
        final StringBuilder paragraph = new StringBuilder();
        int paragraphPage;
        final List<String> rows = new ArrayList<>();
        int tablePage;
        int page;
        int blankRun;

        State(List<Block> blocks) {
            this.blocks = blocks;
        }

        void paragraphLine(String line) {
            if (paragraph.isEmpty()) {
                paragraphPage = page;
                paragraph.append(line);
                return;
            }
            int last = paragraph.length() - 1;
            boolean hyphenated = paragraph.charAt(last) == '-' && last > 0
                    && Character.isLetter(paragraph.charAt(last - 1))
                    && Character.isLowerCase(line.charAt(0));
            if (hyphenated) {
                paragraph.setLength(last);
                paragraph.append(line);
            } else {
                paragraph.append(' ').append(line);
            }
        }

        void flushParagraph() {
            if (!paragraph.isEmpty()) {
                String text = paragraph.toString().replaceAll("\\s{2,}", " ").strip();
                blocks.add(Block.paragraph(text, paragraphPage, page));
                paragraph.setLength(0);
            }
        }

        void tableRow(String raw) {
            if (rows.isEmpty()) {
                tablePage = page;
            }
            rows.add(raw.strip());
        }

        void flushTable() {
            if (rows.isEmpty()) {
                return;
            }
            if (rows.size() >= 2 && columnsAlign(rows)) {
                blocks.add(Block.table(rows, tablePage, page));
            } else {
                // Spaced-out lines whose gaps do not line up (wide fonts, justified text) are prose.
                for (String row : rows) {
                    paragraphLine(row.replaceAll("\\s{2,}", " "));
                }
                flushParagraph();
            }
            rows.clear();
        }
    }

    /**
     * True when at least two cell start positions (after a 3+ space gap) are shared, within two characters,
     * by most rows. Table cells line up; the gaps in spaced-out prose do not.
     */
    static boolean columnsAlign(List<String> rows) {
        List<List<Integer>> starts = new ArrayList<>();
        for (String row : rows) {
            List<Integer> s = new ArrayList<>();
            var m = CELL_GAP.matcher(row);
            while (m.find()) {
                s.add(m.end());
            }
            starts.add(s);
        }
        int shared = 0;
        for (int candidate : starts.getFirst()) {
            int rowsWithIt = 0;
            for (List<Integer> s : starts) {
                if (s.stream().anyMatch(x -> Math.abs(x - candidate) <= 2)) {
                    rowsWithIt++;
                }
            }
            if (rowsWithIt * 4 >= rows.size() * 3) {
                shared++;
            }
        }
        return shared >= 2;
    }
}
