package retrievalpost.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/** Where retrieval-pre is: {@code app.retrieval.*}. */
@ConfigurationProperties(prefix = "app.retrieval")
public record PreRetrievalProperties(
        @DefaultValue("http://localhost:8081") String url,
        @DefaultValue("15s") Duration timeout) {
}
