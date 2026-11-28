package ingeststatic;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Generates small PDFs for tests, so fixtures are deterministic and free of licensing questions.
 * Standard 14 fonts only cover WinAnsi, so fixtures use ASCII text; Romanian diacritics are covered by
 * string-level parser tests.
 */
public final class TestPdfs {

    private static final PDType1Font FONT = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    private static final PDType1Font BOLD = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
    private static final float LEADING = 14f;

    /** A positioned line of text. */
    public record TextLine(float x, float y, String text, boolean bold, float size) {
        public TextLine(float x, float y, String text, boolean bold) {
            this(x, y, text, bold, 10);
        }

        public static TextLine at(float x, float y, String text) {
            return new TextLine(x, y, text, false);
        }
    }

    private TestPdfs() {
    }

    public static byte[] pdf(String title, List<List<TextLine>> pages) {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (title != null) {
                PDDocumentInformation info = new PDDocumentInformation();
                info.setTitle(title);
                doc.setDocumentInformation(info);
            }
            for (List<TextLine> lines : pages) {
                PDPage page = new PDPage(PDRectangle.LETTER);
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    for (TextLine l : lines) {
                        cs.beginText();
                        cs.setFont(l.bold() ? BOLD : FONT, l.size());
                        cs.newLineAtOffset(l.x(), l.y());
                        cs.showText(l.text());
                        cs.endText();
                    }
                }
            }
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** One page: a full-width title, then two columns of 30 lines each. */
    public static byte[] twoColumn() {
        List<TextLine> lines = new ArrayList<>();
        lines.add(new TextLine(150, 740, "OFFICIAL JOURNAL OF THE EUROPEAN UNION - REGULATION ON DATA", true));
        float y = 700;
        for (int i = 1; i <= 30; i++) {
            lines.add(TextLine.at(50, y, "Left column sentence " + i + " about lawful processing here."));
            lines.add(TextLine.at(320, y, "Right column sentence " + i + " about data subject rights."));
            y -= LEADING;
        }
        return pdf("Two column sample", List.of(lines));
    }

    /** One page: heading, paragraph, a 5-row table with three cells per row, paragraph. */
    public static byte[] table() {
        List<TextLine> lines = new ArrayList<>();
        float y = 740;
        lines.add(new TextLine(50, y, "Article 7", true));
        y -= LEADING;
        lines.add(TextLine.at(50, y, "Retention periods for student records are listed in the table below."));
        y -= 2 * LEADING;
        String[][] rows = {
                {"Record type", "Retention", "Owner"},
                {"Exam papers", "1 year", "Faculty office"},
                {"Final grades", "Permanent", "Registrar"},
                {"Admission files", "5 years", "Admissions"},
                {"Disciplinary files", "10 years", "Legal office"},
        };
        for (String[] row : rows) {
            lines.add(TextLine.at(60, y, row[0]));
            lines.add(TextLine.at(250, y, row[1]));
            lines.add(TextLine.at(420, y, row[2]));
            y -= LEADING;
        }
        y -= LEADING;
        lines.add(TextLine.at(50, y, "Records past their retention period are destroyed under supervision."));
        return pdf("Retention table", List.of(lines));
    }

    /**
     * A regulation of {@code pages} pages: a running header and page-number footer on each page, a chapter
     * heading on page 1, and three articles per page with two paragraphs each.
     */
    public static byte[] regulation(int pages) {
        List<List<TextLine>> doc = new ArrayList<>();
        int article = 1;
        for (int p = 1; p <= pages; p++) {
            List<TextLine> lines = new ArrayList<>();
            lines.add(TextLine.at(50, 760, "University Regulation on Examinations"));
            lines.add(TextLine.at(300, 30, String.valueOf(p)));
            float y = 720;
            if (p == 1) {
                lines.add(new TextLine(50, y, "CHAPTER I General provisions", true));
                y -= 2 * LEADING;
            }
            for (int a = 0; a < 3; a++, article++) {
                lines.add(new TextLine(50, y, "Article " + article, true));
                y -= LEADING;
                for (int para = 1; para <= 2; para++) {
                    String[] text = paragraph(article, para);
                    for (String t : text) {
                        lines.add(TextLine.at(50, y, t));
                        y -= LEADING;
                    }
                }
                y -= LEADING;
            }
            doc.add(lines);
        }
        return pdf("Regulation on Examinations", doc);
    }

    private static String[] paragraph(int article, int para) {
        return new String[] {
                "(" + para + ") Under article " + article + " the faculty shall publish the examination calendar",
                "at least thirty days before the session and shall inform students of any change in writing.",
                "Students may contest a grade within five working days after the results are published.",
        };
    }

    public static byte[] notAPdf() {
        return "This is a plain text file renamed to .pdf\n".getBytes();
    }

    /** A valid header followed by garbage. */
    public static byte[] corrupt() {
        byte[] bytes = new byte[2048];
        byte[] header = "%PDF-1.7\n".getBytes();
        System.arraycopy(header, 0, bytes, 0, header.length);
        for (int i = header.length; i < bytes.length; i++) {
            bytes[i] = (byte) (i * 31);
        }
        return bytes;
    }
}
