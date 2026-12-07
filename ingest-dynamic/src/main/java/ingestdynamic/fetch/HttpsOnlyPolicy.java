package ingestdynamic.fetch;

import java.net.URI;
import java.util.Locale;

/**
 * Accepts absolute {@code https} URLs with a host and no user info. With {@code httpsOnly = false}, plain
 * {@code http} is accepted too (tests against a local server; never in production).
 */
public final class HttpsOnlyPolicy implements UrlPolicy {

    private final boolean httpsOnly;

    public HttpsOnlyPolicy(boolean httpsOnly) {
        this.httpsOnly = httpsOnly;
    }

    @Override
    public void check(URI uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        boolean allowed = scheme.equals("https") || (!httpsOnly && scheme.equals("http"));
        if (!allowed) {
            throw new FetchException(uri, httpsOnly ? "Only https URLs are fetched" : "Only http(s) URLs are fetched");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new FetchException(uri, "URL has no host");
        }
        if (uri.getRawUserInfo() != null) {
            throw new FetchException(uri, "URLs with user info are not fetched");
        }
    }
}
