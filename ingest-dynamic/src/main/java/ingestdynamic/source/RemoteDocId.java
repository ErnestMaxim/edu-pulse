package ingestdynamic.source;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Locale;

/** Stable ids and display names for remote documents. */
public final class RemoteDocId {

    private RemoteDocId() {
    }

    /**
     * The canonical URL, used as {@code doc_id}: lower case (retrieval lower-cases {@code doc_id} filters), Unicode
     * NFC, no fragment, no default port, no trailing slash. The query is kept, it can select the content.
     * The same page always gets the same id, so a changed page updates its document instead of adding one.
     */
    public static String of(URI url) {
        String scheme = url.getScheme().toLowerCase(Locale.ROOT);
        String host = url.getHost().toLowerCase(Locale.ROOT);
        int port = url.getPort();
        boolean defaultPort = port == -1 || (scheme.equals("https") && port == 443)
                || (scheme.equals("http") && port == 80);
        String path = url.getRawPath() == null ? "" : url.getRawPath();
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        String query = url.getRawQuery() == null ? "" : "?" + url.getRawQuery();
        String id = scheme + "://" + host + (defaultPort ? "" : ":" + port) + path + query;
        return Normalizer.normalize(id, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    /** The {@code source} field: the last path segment (decoded), else the host. */
    public static String sourceName(URI url) {
        String path = url.getRawPath() == null ? "" : url.getRawPath();
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        int slash = path.lastIndexOf('/');
        String last = slash < 0 ? path : path.substring(slash + 1);
        if (last.isEmpty()) {
            return url.getHost();
        }
        try {
            return URLDecoder.decode(last.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return last;
        }
    }
}
