package ingeststatic.source;

/** A file that cannot be ingested (wrong location, not a PDF, corrupt, no text). Nothing is stored for it. */
public class InvalidDocumentException extends RuntimeException {

    public InvalidDocumentException(String message) {
        super(message);
    }

    public InvalidDocumentException(String message, Throwable cause) {
        super(message, cause);
    }
}
