package ingestdynamic.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Settings under {@code app.*} used by remote ingestion (see docs/dynamic-ingestion.md). */
@ConfigurationProperties(prefix = "app")
public record DynamicIngestProperties(
        @DefaultValue Ingest ingest,
        @DefaultValue Chunk chunk,
        @DefaultValue Github github) {

    /**
     * @param timeoutSeconds deadline for one request: connect, headers and body
     * @param httpsOnly      refuse plain http; keep {@code true} outside tests
     * @param maxRedirects   redirects followed per request, each one checked again
     * @param maxSizeMb      PDFs larger than this are rejected (the download limit itself comes with S2-T4)
     * @param maxBatchSize   most sources accepted in one request
     * @param userAgent      sent with every request
     */
    public record Ingest(
            @DefaultValue("10") int timeoutSeconds,
            @DefaultValue("true") boolean httpsOnly,
            @DefaultValue("5") int maxRedirects,
            @DefaultValue("20") int maxSizeMb,
            @DefaultValue("50") int maxBatchSize,
            @DefaultValue("edu-pulse-ingest/1.0") String userAgent) {

        public Ingest {
            if (timeoutSeconds <= 0) {
                throw new IllegalArgumentException("app.ingest.timeout-seconds must be positive, got " + timeoutSeconds);
            }
            if (maxRedirects < 0) {
                throw new IllegalArgumentException("app.ingest.max-redirects must be >= 0, got " + maxRedirects);
            }
        }
    }

    /** Same meaning and defaults as in ingest-static, so both services chunk alike. */
    public record Chunk(
            @DefaultValue("800") int size,
            @DefaultValue("100") int overlap,
            @DefaultValue("50") int minTokens) {
    }

    /**
     * @param token    optional API token; raises the rate limit from 60 to 5000 requests per hour
     * @param maxFiles most Markdown files ingested from one repository
     */
    public record Github(
            @DefaultValue("https://api.github.com") String apiUrl,
            @DefaultValue("https://raw.githubusercontent.com") String rawUrl,
            @DefaultValue("github.com") String webHost,
            @DefaultValue("") String token,
            @DefaultValue("200") int maxFiles) {
    }
}
