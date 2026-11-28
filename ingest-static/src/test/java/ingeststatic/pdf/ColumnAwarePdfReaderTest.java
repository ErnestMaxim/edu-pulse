package ingeststatic.pdf;

import ingeststatic.TestPdfs;
import ingeststatic.pdf.ColumnAwarePdfReader.ReadResult;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ColumnAwarePdfReaderTest {

    private final ColumnAwarePdfReader reader = new ColumnAwarePdfReader();

    private ReadResult read(byte[] pdf) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return reader.read(doc);
        }
    }

    @Test
    void twoColumnPageIsReadColumnByColumn() throws Exception {
        String text = read(TestPdfs.twoColumn()).pages().getFirst().text();
        List<String> lines = text.lines().filter(l -> !l.isBlank()).map(l -> l.strip().replaceAll("\\s+", " ")).toList();

        assertThat(lines).noneMatch(l -> l.contains("Left column") && l.contains("Right column"));
        // The layout stripper widens gaps between wide (bold, capital) glyphs; the parser collapses them.
        assertThat(lines.getFirst()).contains("OFFICIAL JOURNAL");
        int lastLeft = lastIndexContaining(lines, "Left column");
        int firstRight = firstIndexContaining(lines, "Right column");
        assertThat(lastLeft).isLessThan(firstRight);
        assertThat(lines.stream().filter(l -> l.contains("Left column")).count()).isEqualTo(30);
        assertThat(lines.stream().filter(l -> l.contains("Right column")).count()).isEqualTo(30);
        // Order inside a column is preserved.
        assertThat(lines.get(firstIndexContaining(lines, "Left column"))).contains("sentence 1 ");
        assertThat(lines.get(lastLeft)).contains("sentence 30 ");
    }

    @Test
    void singleColumnTableKeepsCellsOnOneLineWithGaps() throws Exception {
        String text = read(TestPdfs.table()).pages().getFirst().text();
        String row = text.lines().filter(l -> l.contains("Final grades")).findFirst().orElseThrow();
        assertThat(row).contains("Permanent").contains("Registrar").containsPattern("grades {3,}Permanent");
    }

    @Test
    void runningHeaderAndPageNumbersAreRemoved() throws Exception {
        ReadResult result = read(TestPdfs.regulation(4));
        assertThat(result.pages()).hasSize(4);
        for (var page : result.pages()) {
            assertThat(page.text()).doesNotContain("University Regulation on Examinations");
            assertThat(page.text().lines().map(String::strip)).doesNotContain(String.valueOf(page.pageNumber()));
        }
        assertThat(result.title()).isEqualTo("Regulation on Examinations");
    }

    @Test
    void narrowGlyphsAreNotDropped() throws Exception {
        // Small font with narrow letters: the 4pt character grid of Spring AI's layout stripper loses some.
        List<TestPdfs.TextLine> lines = new ArrayList<>();
        float y = 740;
        for (int i = 0; i < 8; i++, y -= 9) {
            lines.add(new TestPdfs.TextLine(50, y, "quality information fiscal facility little ill-fitting", false, 6));
        }
        String text = read(TestPdfs.pdf(null, List.of(lines))).pages().getFirst().text();
        assertThat(text.lines().filter(l -> !l.isBlank()))
                .hasSize(8)
                .allMatch(l -> l.equals("quality information fiscal facility little ill-fitting"));
    }

    @Test
    void paragraphBreaksFollowVerticalSpacing() throws Exception {
        String text = read(TestPdfs.table()).pages().getFirst().text();
        assertThat(text).startsWith("Article 7\nRetention periods for student records are listed in the table below.\n\n");
    }

    @Test
    void headerRemovalDropsRepeatedEdgeLinesButKeepsRepeatedBodyTextAndHeadings() {
        List<List<String>> pages = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            pages.add(new ArrayList<>(List.of("Official Journal L 119/" + i, "Article " + (i * 3),
                    "Body " + "x".repeat(i), "Students may contest a grade.", "Body end " + "y".repeat(i),
                    "Page " + i)));
        }
        ColumnAwarePdfReader.removeRunningHeadersAndFooters(pages);
        assertThat(pages.getFirst()).containsExactly("Article 3", "Body x", "Students may contest a grade.",
                "Body end y");
    }

    private static int firstIndexContaining(List<String> lines, String s) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(s)) {
                return i;
            }
        }
        return -1;
    }

    private static int lastIndexContaining(List<String> lines, String s) {
        for (int i = lines.size() - 1; i >= 0; i--) {
            if (lines.get(i).contains(s)) {
                return i;
            }
        }
        return -1;
    }
}
