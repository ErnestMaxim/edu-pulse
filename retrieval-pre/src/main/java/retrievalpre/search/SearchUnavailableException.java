package retrievalpre.search;

/** The embedding model or the database could not answer. */
public class SearchUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public SearchUnavailableException(Throwable cause) {
        super("Search is temporarily unavailable", cause);
    }
}
