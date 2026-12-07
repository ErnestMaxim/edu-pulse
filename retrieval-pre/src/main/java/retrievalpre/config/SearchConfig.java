package retrievalpre.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import retrievalpre.filter.MetadataFilterParser;
import retrievalpre.query.QueryNormalizer;
import retrievalpre.search.SearchService;

@Configuration(proxyBeanMethods = false)
public class SearchConfig {

    private static final Logger log = LoggerFactory.getLogger(SearchConfig.class);

    @Bean
    MetadataFilterParser metadataFilterParser(RetrievalProperties props) {
        MetadataFilterParser parser = new MetadataFilterParser(props.filter().allowedFields(),
                props.filter().allowedOperators());
        log.info("Filterable fields: {}; operators: {}", parser.fieldNames(), props.filter().allowedOperators());
        return parser;
    }

    @Bean
    SearchService searchService(VectorStore vectorStore, QueryNormalizer normalizer, MetadataFilterParser parser,
                                RetrievalProperties props) {
        return new SearchService(vectorStore, normalizer, parser, props.topK(), props.similarityThreshold());
    }
}
