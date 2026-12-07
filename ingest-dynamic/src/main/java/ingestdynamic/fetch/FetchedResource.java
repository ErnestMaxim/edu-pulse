package ingestdynamic.fetch;

import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;

/**
 * A successful (2xx) response.
 *
 * @param requested   the URL that was asked for
 * @param finalUri    the URL that answered, after redirects
 * @param contentType the {@code Content-Type} header, or empty
 * @param body        the response body
 * @param fetchedAt   when the response was received
 */
public record FetchedResource(URI requested, URI finalUri, int status, String contentType, byte[] body,
                              Instant fetchedAt) {

    /** The media type without parameters, lower case, for example {@code text/html}. */
    public String mediaType() {
        int semi = contentType.indexOf(';');
        return (semi < 0 ? contentType : contentType.substring(0, semi)).trim().toLowerCase(Locale.ROOT);
    }

    /** The body as text, in the charset of the {@code Content-Type} header, UTF-8 when absent or unknown. */
    public String text() {
        return new String(body, charset().orElse(StandardCharsets.UTF_8));
    }

    /** The charset named in the {@code Content-Type} header, if any. */
    public Optional<Charset> charset() {
        for (String param : contentType.split(";")) {
            String p = param.trim();
            if (p.regionMatches(true, 0, "charset=", 0, 8)) {
                try {
                    return Optional.of(Charset.forName(p.substring(8).replace("\"", "").trim()));
                } catch (IllegalArgumentException e) {
                    return Optional.empty();
                }
            }
        }
        return Optional.empty();
    }
}
