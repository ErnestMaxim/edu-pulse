package ingeststatic.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings under {@code app.*}. Every value can be overridden by an environment variable
 * (see docs/ingestion.md).
 */
@ConfigurationProperties(prefix = "app")
public record IngestProperties(
        @DefaultValue Resources resources,
        @DefaultValue Chunk chunk,
        @DefaultValue Manifest manifest,
        @DefaultValue Ingest ingest) {

    /** Root folder that holds {@code <tenant>/<category>/<file>.pdf}. */
    public record Resources(@DefaultValue("./resources") String path) {
    }

    /**
     * Chunking, measured in tokens (cl100k_base, the tokenizer of the OpenAI embedding models).
     *
     * @param size      target maximum tokens per chunk
     * @param overlap   tokens repeated from the end of the previous chunk
     * @param minTokens chunks smaller than this are merged into their neighbour where possible
     */
    public record Chunk(
            @DefaultValue("800") int size,
            @DefaultValue("100") int overlap,
            @DefaultValue("50") int minTokens) {

        public Chunk {
            if (size <= 0) {
                throw new IllegalArgumentException("app.chunk.size must be positive, got " + size);
            }
            if (overlap < 0 || overlap >= size) {
                throw new IllegalArgumentException(
                        "app.chunk.overlap must be >= 0 and smaller than app.chunk.size, got " + overlap);
            }
        }
    }

    public record Manifest(@DefaultValue("true") boolean enabled) {
    }

    /**
     * @param onStartup  scan and ingest the resource folder when the service starts
     * @param maxFileMb  files larger than this are rejected before parsing
     */
    public record Ingest(
            @DefaultValue("false") boolean onStartup,
            @DefaultValue("100") int maxFileMb) {
    }
}
