package ingestdynamic.fetch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The only way ingest-dynamic talks to the Internet. Every request goes through here so the controls stay in
 * one place:
 * <ul>
 *   <li>every URL, including each redirect target, is checked by the {@link UrlPolicy} before it is requested
 *       (HTTPS only for now; S2-T4 adds the allowlist and the private-network checks);</li>
 *   <li>redirects are followed by hand, at most {@code maxRedirects} times;</li>
 *   <li>one deadline covers connecting, the headers and the whole body, so a slow server cannot hang a batch;</li>
 *   <li>extra headers (for example a GitHub token) are only sent to the host they were given for, and are
 *       dropped when a redirect leads to another host;</li>
 *   <li>anything but a 2xx response is a {@link FetchException} naming the URL and the status.</li>
 * </ul>
 */
public class SafeFetcher {

    private static final Logger log = LoggerFactory.getLogger(SafeFetcher.class);

    private final HttpClient client;
    private final UrlPolicy policy;
    private final Duration timeout;
    private final int maxRedirects;
    private final String userAgent;
    private final Clock clock;

    public SafeFetcher(UrlPolicy policy, Duration timeout, int maxRedirects, String userAgent, Clock clock) {
        this(HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(), policy, timeout, maxRedirects, userAgent, clock);
    }

    SafeFetcher(HttpClient client, UrlPolicy policy, Duration timeout, int maxRedirects, String userAgent,
                Clock clock) {
        if (client.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException("The client must not follow redirects: SafeFetcher checks each hop");
        }
        this.client = client;
        this.policy = Objects.requireNonNull(policy);
        this.timeout = timeout;
        this.maxRedirects = maxRedirects;
        this.userAgent = userAgent;
        this.clock = clock;
    }

    public FetchedResource fetch(URI uri) {
        return fetch(uri, Map.of());
    }

    /**
     * Fetches {@code uri}, following redirects.
     *
     * @param headers extra request headers, sent only while the request stays on the host of {@code uri}
     * @throws FetchException if the URL is refused, the request fails or times out, or the status is not 2xx
     */
    public FetchedResource fetch(URI uri, Map<String, String> headers) {
        URI current = uri;
        String originalHost = hostOf(uri);
        for (int hop = 0; ; hop++) {
            policy.check(current);
            boolean sameHost = Objects.equals(originalHost, hostOf(current));
            HttpResponse<byte[]> response = send(current, sameHost ? headers : Map.of());
            int status = response.statusCode();
            if (isRedirect(status)) {
                String location = response.headers().firstValue("Location")
                        .orElseThrow(() -> new FetchException(uri, status, "Redirect without a Location header",
                                null));
                if (hop >= maxRedirects) {
                    throw new FetchException(uri, status, "More than " + maxRedirects + " redirects", null);
                }
                URI next = current.resolve(location.trim());
                log.debug("redirect {} -> {}", current, next);
                current = next;
                continue;
            }
            if (status < 200 || status > 299) {
                throw new FetchException(uri, status, "HTTP " + status + (current.equals(uri) ? "" : " from " + current),
                        null);
            }
            String contentType = response.headers().firstValue("Content-Type").orElse("");
            return new FetchedResource(uri, current, status, contentType, response.body(), clock.instant());
        }
    }

    private HttpResponse<byte[]> send(URI uri, Map<String, String> headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .GET()
                .timeout(timeout)
                .header("User-Agent", userAgent)
                .header("Accept", "text/html,application/xhtml+xml,application/pdf,text/markdown,text/plain;q=0.9,"
                        + "application/json;q=0.8,*/*;q=0.5");
        headers.forEach(request::setHeader);
        CompletableFuture<HttpResponse<byte[]>> future =
                client.sendAsync(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        try {
            // The request timeout only covers the headers; this deadline also covers the body.
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new FetchException(uri, 0, "Timed out after " + describe(timeout), e);
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new FetchException(uri, 0, "Interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            String reason = cause instanceof java.net.http.HttpTimeoutException
                    ? "Timed out after " + describe(timeout)
                    : cause.getClass().getSimpleName() + (cause.getMessage() == null ? "" : ": " + cause.getMessage());
            throw new FetchException(uri, 0, reason, cause);
        }
    }

    private static String describe(Duration d) {
        return d.toMillis() % 1000 == 0 ? d.toSeconds() + " s" : d.toMillis() + " ms";
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static String hostOf(URI uri) {
        return uri.getHost() == null ? null : uri.getHost().toLowerCase(Locale.ROOT);
    }
}
