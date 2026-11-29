package retrievalpre.query;

/** A query that cannot be searched: missing, blank or too long. */
public class InvalidQueryException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public InvalidQueryException(String message) {
        super(message);
    }
}
