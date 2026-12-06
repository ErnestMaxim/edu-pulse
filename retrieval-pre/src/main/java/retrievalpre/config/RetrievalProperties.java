package retrievalpre.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/** Settings under {@code app.retrieval.*} (see docs/metadata-filtering.md). */
@ConfigurationProperties(prefix = "app.retrieval")
public record RetrievalProperties(
        @DefaultValue("20") int topK,
        @DefaultValue("0.70") double similarityThreshold,
        @DefaultValue FilterSettings filter) {

    public RetrievalProperties {
        if (topK <= 0) {
            throw new IllegalArgumentException("app.retrieval.top-k must be positive, got " + topK);
        }
        if (similarityThreshold < 0 || similarityThreshold > 1) {
            throw new IllegalArgumentException(
                    "app.retrieval.similarity-threshold must be between 0 and 1, got " + similarityThreshold);
        }
    }

    public record FilterSettings(
            @DefaultValue({"doc_id", "source", "doc_category", "language", "version", "page", "is_latest"})
            List<String> allowedFields,
            @DefaultValue({"eq", "ne", "in", "gt", "gte", "lt", "lte"})
            List<String> allowedOperators) {
    }
}
