package ingeststatic.pdf;

import ingeststatic.source.InvalidDocumentException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Reads a file, computes its checksum and opens it as a PDF, rejecting anything that is not a usable PDF. */
public class PdfLoader {

    private static final byte[] MAGIC = "%PDF-".getBytes(StandardCharsets.US_ASCII);
    /** The PDF spec allows junk before the header; readers accept it within the first 1024 bytes. */
    private static final int HEADER_WINDOW = 1024;

    private final long maxBytes;

    public PdfLoader(int maxFileMb) {
        this.maxBytes = (long) maxFileMb * 1024 * 1024;
    }

    public byte[] readBytes(Path file) {
        try {
            long size = Files.size(file);
            if (size == 0) {
                throw new InvalidDocumentException("File is empty");
            }
            if (size > maxBytes) {
                throw new InvalidDocumentException("File is " + size / (1024 * 1024) + " MB, the limit is "
                        + maxBytes / (1024 * 1024) + " MB (app.ingest.max-file-mb)");
            }
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new InvalidDocumentException("Cannot read file: " + e.getMessage(), e);
        }
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Opens the bytes as a PDF. The caller closes the returned document. */
    public PDDocument open(byte[] bytes) {
        if (!hasPdfHeader(bytes)) {
            throw new InvalidDocumentException("Not a PDF file: the %PDF- header is missing");
        }
        PDDocument doc;
        try {
            doc = Loader.loadPDF(bytes);
        } catch (IOException e) {
            throw new InvalidDocumentException("Corrupt or unreadable PDF: " + e.getMessage(), e);
        }
        try {
            if (doc.getNumberOfPages() == 0) {
                throw new InvalidDocumentException("PDF has no pages");
            }
            if (doc.isEncrypted() && !doc.getCurrentAccessPermission().canExtractContent()) {
                throw new InvalidDocumentException("PDF is encrypted and does not allow text extraction");
            }
            return doc;
        } catch (RuntimeException e) {
            closeQuietly(doc);
            throw e;
        }
    }

    static boolean hasPdfHeader(byte[] bytes) {
        int limit = Math.min(bytes.length - MAGIC.length, HEADER_WINDOW);
        outer:
        for (int i = 0; i <= limit; i++) {
            for (int j = 0; j < MAGIC.length; j++) {
                if (bytes[i + j] != MAGIC[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static void closeQuietly(PDDocument doc) {
        try {
            doc.close();
        } catch (IOException ignored) {
            // nothing useful to do
        }
    }
}
