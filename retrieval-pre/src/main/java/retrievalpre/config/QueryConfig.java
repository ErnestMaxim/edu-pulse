package retrievalpre.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import retrievalpre.query.QueryNormalizer;

@Configuration(proxyBeanMethods = false)
public class QueryConfig {

    private static final Logger log = LoggerFactory.getLogger(QueryConfig.class);

    @Bean
    QueryNormalizer queryNormalizer(QueryProperties props) {
        QueryNormalizer normalizer = new QueryNormalizer(props.normalization().stripPolitePrefixes(),
                props.normalization().trimQuestionMark(), props.maxLength());
        log.info("Query normalization rules, in order: {}; maximum length {}", normalizer.ruleNames(),
                props.maxLength());
        return normalizer;
    }
}
