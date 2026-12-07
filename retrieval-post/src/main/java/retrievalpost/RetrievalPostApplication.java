package retrievalpost;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import retrievalpost.config.PreRetrievalProperties;
import retrievalpost.config.RerankProperties;

/** Story 4: post-retrieval. */
@SpringBootApplication
@EnableConfigurationProperties({RerankProperties.class, PreRetrievalProperties.class})
public class RetrievalPostApplication {
    public static void main(String[] args) {
        SpringApplication.run(RetrievalPostApplication.class, args);
    }
}
