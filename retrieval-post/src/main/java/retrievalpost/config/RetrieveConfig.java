package retrievalpost.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import retrievalpost.rerank.RerankService;
import retrievalpost.rerank.Reranker;
import retrievalpost.rerank.TeiReranker;
import retrievalpost.retrieval.CandidateSource;
import retrievalpost.retrieval.PreRetrievalClient;
import retrievalpost.stitch.PgChunkSource;
import retrievalpost.stitch.StitchService;
import retrievalpost.web.RetrieveController.RetrieveSettings;

@Configuration(proxyBeanMethods = false)
public class RetrieveConfig {

    private static final Logger log = LoggerFactory.getLogger(RetrieveConfig.class);

    @Bean
    CandidateSource candidateSource(PreRetrievalProperties props) {
        return new PreRetrievalClient(props.url(), props.timeout());
    }

    @Bean
    Reranker reranker(RerankProperties props) {
        return new TeiReranker(props.url(), props.timeout());
    }

    @Bean
    RerankService rerankService(Reranker reranker, RerankProperties props) {
        log.info("Reranking {}: top-{} to top-{}, model {}@{}, timeout {}", props.enabled() ? "on" : "off",
                props.topN(), props.topK(), props.model(), props.revision(), props.timeout());
        return new RerankService(reranker, props.topK(), props.timeout());
    }

    @Bean
    StitchService stitchService(JdbcClient jdbc,
                                @Value("${app.stitch.token-budget:2000}") int budget,
                                @Value("${app.stitch.neighbors:1}") int neighbors,
                                @Value("${spring.ai.vectorstore.pgvector.schema-name:public}") String schema,
                                @Value("${spring.ai.vectorstore.pgvector.table-name:vector_store}") String table) {
        log.info("Stitching up to {} neighbors on each side, token budget {}", neighbors, budget);
        JTokkitTokenCountEstimator estimator = new JTokkitTokenCountEstimator();
        return new StitchService(new PgChunkSource(jdbc, schema, table), estimator::estimate, budget, neighbors);
    }

    @Bean
    RetrieveSettings retrieveSettings(RerankProperties props) {
        return new RetrieveSettings(props.topN(), props.enabled(), props.model() + "@" + props.revision());
    }
}
