package retrievalpost.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/** Settings under {@code app.rerank.*} (see docs/reranker.md). */
@ConfigurationProperties(prefix = "app.rerank")
public record RerankProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("20") int topN,
        @DefaultValue("5") int topK,
        @DefaultValue("http://localhost:8090") String url,
        @DefaultValue("cross-encoder/mmarco-mMiniLMv2-L12-H384-v1") String model,
        @DefaultValue("1427fd652930e4ba29e8149678df786c240d8825") String revision,
        @DefaultValue("10s") Duration timeout) {

    public RerankProperties {
        if (topK < 1 || topN < topK || topN > 100) {
            throw new IllegalArgumentException(
                    "Need 1 <= app.rerank.top-k <= app.rerank.top-n <= 100, got " + topK + " and " + topN);
        }
    }
}
