package retrievalpre.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Settings under {@code app.query.*} (see docs/query-normalization.md). */
@ConfigurationProperties(prefix = "app.query")
public record QueryProperties(
        @DefaultValue("2000") int maxLength,
        @DefaultValue Normalization normalization) {

    public record Normalization(
            @DefaultValue("true") boolean stripPolitePrefixes,
            @DefaultValue("true") boolean trimQuestionMark) {
    }
}
