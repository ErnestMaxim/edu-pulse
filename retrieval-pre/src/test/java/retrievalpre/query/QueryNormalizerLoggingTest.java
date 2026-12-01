package retrievalpre.query;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static org.assertj.core.api.Assertions.assertThat;

class QueryNormalizerLoggingTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(QueryNormalizer.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    @BeforeEach
    void attach() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
    }

    @Test
    void logsTheOriginalQuery() {
        new QueryNormalizer(true, true, 2000).normalize("Please, what is GDPR?");

        assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage)
                .containsExactly("Query normalized: original=\"Please, what is GDPR?\" normalized=\"what is GDPR\"");
    }

    @Test
    void aQueryCannotForgeALogLine() {
        new QueryNormalizer(true, true, 2000).normalize("grades\n2026 ERROR \"fake\"");

        assertThat(appender.list).singleElement().extracting(ILoggingEvent::getFormattedMessage).asString()
                .doesNotContain("\n")
                .contains("original=\"grades\\n2026 ERROR \\\"fake\\\"\"");
    }
}
