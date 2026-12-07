package retrievalpost.retrieval;

/** retrieval-pre refused the request; its status and problem body are handed back to the caller. */
public class SearchRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int status;
    private final String body;

    public SearchRejectedException(int status, String body) {
        super("Search rejected with status " + status);
        this.status = status;
        this.body = body;
    }

    public int status() {
        return status;
    }

    public String body() {
        return body;
    }
}
