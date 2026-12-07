package ingestdynamic.fetch;

import ingestdynamic.TestServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SafeFetcherTest {

    private static final Instant NOW = Instant.parse("2026-12-07T10:00:00Z");
    private final TestServer server = new TestServer();

    @AfterEach
    void stop() {
        server.close();
    }

    private static SafeFetcher fetcher(UrlPolicy policy, Duration timeout) {
        return new SafeFetcher(policy, timeout, 3, "test-agent", Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static SafeFetcher plainHttpAllowed() {
        return fetcher(new HttpsOnlyPolicy(false), Duration.ofSeconds(5));
    }

    @Test
    void httpUrlIsRefusedBeforeAnyRequestIsSent() {
        server.serve("/page", "text/html", "<p>hi</p>");
        SafeFetcher httpsOnly = fetcher(new HttpsOnlyPolicy(true), Duration.ofSeconds(5));

        assertThatThrownBy(() -> httpsOnly.fetch(server.url("/page")))
                .isInstanceOf(FetchException.class)
                .hasMessageContaining("Only https URLs are fetched");
        assertThat(server.received()).isEmpty();
    }

    @Test
    void policyRefusesOtherSchemesHostlessUrlsAndUserInfo() {
        HttpsOnlyPolicy policy = new HttpsOnlyPolicy(true);

        assertThatThrownBy(() -> policy.check(URI.create("file:///etc/passwd"))).isInstanceOf(FetchException.class);
        assertThatThrownBy(() -> policy.check(URI.create("ftp://example.org/a.pdf"))).isInstanceOf(FetchException.class);
        assertThatThrownBy(() -> policy.check(URI.create("https://user:pw@example.org/")))
                .hasMessageContaining("user info");
        policy.check(URI.create("https://example.org/a.pdf"));
    }

    @Test
    void returnsBodyContentTypeAndFetchTime() {
        server.serve("/page", "text/html; charset=windows-1252", "café".getBytes(java.nio.charset.Charset.forName("windows-1252")));

        FetchedResource r = plainHttpAllowed().fetch(server.url("/page"));

        assertThat(r.status()).isEqualTo(200);
        assertThat(r.mediaType()).isEqualTo("text/html");
        assertThat(r.text()).isEqualTo("café");
        assertThat(r.fetchedAt()).isEqualTo(NOW);
        assertThat(server.received()).singleElement()
                .satisfies(req -> assertThat(req.headers().getFirst("User-Agent")).isEqualTo("test-agent"));
    }

    @Test
    void notFoundIsAFetchExceptionWithTheStatus() {
        assertThatThrownBy(() -> plainHttpAllowed().fetch(server.url("/missing")))
                .isInstanceOfSatisfying(FetchException.class, e -> {
                    assertThat(e.status()).isEqualTo(404);
                    assertThat(e.getMessage()).isEqualTo("HTTP 404");
                });
    }

    @Test
    void followsRedirectsAndReportsTheFinalUrl() {
        server.redirect("/old", "/new").serve("/new", "text/plain", "moved here");

        FetchedResource r = plainHttpAllowed().fetch(server.url("/old"));

        assertThat(r.text()).isEqualTo("moved here");
        assertThat(r.requested()).isEqualTo(server.url("/old"));
        assertThat(r.finalUri()).isEqualTo(server.url("/new"));
    }

    @Test
    void everyRedirectTargetIsCheckedByThePolicy() {
        server.redirect("/old", "/forbidden").serve("/forbidden", "text/plain", "secret");
        UrlPolicy policy = new HttpsOnlyPolicy(false).and(uri -> {
            if (uri.getPath().startsWith("/forbidden")) {
                throw new FetchException(uri, "Refused by test policy");
            }
        });

        assertThatThrownBy(() -> fetcher(policy, Duration.ofSeconds(5)).fetch(server.url("/old")))
                .hasMessage("Refused by test policy");
        assertThat(server.received()).extracting(TestServer.Received::path).containsExactly("/old");
    }

    @Test
    void stopsAfterTooManyRedirects() {
        server.redirect("/loop", "/loop");

        assertThatThrownBy(() -> plainHttpAllowed().fetch(server.url("/loop")))
                .hasMessage("More than 3 redirects");
    }

    @Test
    void extraHeadersAreDroppedWhenARedirectLeavesTheHost() {
        server.redirect("/api", server.baseByIp().resolve("/elsewhere").toString())
                .serve("/elsewhere", "text/plain", "ok");

        plainHttpAllowed().fetch(server.url("/api"), Map.of("Authorization", "Bearer secret-token"));

        assertThat(server.received()).hasSize(2);
        assertThat(server.received().get(0).headers().getFirst("Authorization")).isEqualTo("Bearer secret-token");
        assertThat(server.received().get(1).headers().containsKey("Authorization")).isFalse();
    }

    @Test
    void slowServerTimesOut() {
        server.slow("/slow", 3_000);

        long start = System.nanoTime();
        assertThatThrownBy(() -> fetcher(new HttpsOnlyPolicy(false), Duration.ofMillis(300)).fetch(server.url("/slow")))
                .isInstanceOf(FetchException.class)
                .hasMessageStartingWith("Timed out");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void textFallsBackToUtf8() {
        server.serve("/md", "text/markdown", "și ț".getBytes(StandardCharsets.UTF_8));

        assertThat(plainHttpAllowed().fetch(server.url("/md")).text()).isEqualTo("și ț");
    }
}
