package retrievalpre.filter;

/** A filter or search parameter that is not accepted. The message is safe to return to the caller. */
public class InvalidFilterException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public InvalidFilterException(String message) {
        super(message);
    }
}
