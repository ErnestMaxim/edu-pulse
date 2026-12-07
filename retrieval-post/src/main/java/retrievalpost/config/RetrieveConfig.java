package retrievalpost.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import retrievalpost.rerank.RerankService;
import retrievalpost.rerank.Reranker;
import retrievalpost.rerank.TeiReranker;
import retrievalpost.retrieval.CandidateSource;
import retrievalpost.retrieval.PreRetrievalClient;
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
    RetrieveSettings retrieveSettings(RerankProperties props) {
        return new RetrieveSettings(props.topN(), props.enabled(), props.model() + "@" + props.revision());
    }
}
