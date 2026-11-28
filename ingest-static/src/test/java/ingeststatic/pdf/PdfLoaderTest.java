package ingeststatic.pdf;

import ingeststatic.TestPdfs;
import ingeststatic.source.InvalidDocumentException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PdfLoaderTest {

    private final PdfLoader loader = new PdfLoader(1);

    @Test
    void opensValidPdf() throws Exception {
        try (PDDocument doc = loader.open(TestPdfs.table())) {
            assertThat(doc.getNumberOfPages()).isEqualTo(1);
        }
    }

    @Test
    void rejectsTextFile() {
        assertThatThrownBy(() -> loader.open(TestPdfs.notAPdf()))
                .isInstanceOf(InvalidDocumentException.class).hasMessageContaining("%PDF-");
    }

    @Test
    void rejectsCorruptPdf() {
        assertThatThrownBy(() -> loader.open(TestPdfs.corrupt()))
                .isInstanceOf(InvalidDocumentException.class).hasMessageContaining("Corrupt");
    }

    @Test
    void rejectsEmptyAndOversizedFiles(@TempDir Path dir) throws Exception {
        Path empty = Files.write(dir.resolve("e.pdf"), new byte[0]);
        assertThatThrownBy(() -> loader.readBytes(empty)).hasMessageContaining("empty");
        Path big = Files.write(dir.resolve("b.pdf"), new byte[2 * 1024 * 1024]);
        assertThatThrownBy(() -> loader.readBytes(big)).hasMessageContaining("limit is 1 MB");
    }

    @Test
    void checksumIsSha256Hex() {
        assertThat(PdfLoader.sha256("abc".getBytes()))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
