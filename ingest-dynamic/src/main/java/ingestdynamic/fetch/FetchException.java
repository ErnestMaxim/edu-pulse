package ingestdynamic.fetch;

import java.net.URI;

/** A URL could not be fetched: refused by the policy, timed out, network error or a non-2xx status. */
public class FetchException extends RuntimeException {

    private final URI uri;
    private final int status;

    public FetchException(URI uri, String reason) {
        this(uri, 0, reason, null);
    }

    public FetchException(URI uri, int status, String reason, Throwable cause) {
        super(reason, cause);
        this.uri = uri;
        this.status = status;
    }

    public URI uri() {
        return uri;
    }

    /** HTTP status of the response, or 0 when no response was received. */
    public int status() {
        return status;
    }
}
