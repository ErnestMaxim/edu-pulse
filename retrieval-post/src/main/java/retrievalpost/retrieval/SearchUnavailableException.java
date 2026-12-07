package retrievalpost.retrieval;

/** retrieval-pre could not be reached or failed. */
public class SearchUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public SearchUnavailableException(Throwable cause) {
        super("Search is temporarily unavailable", cause);
    }
}
