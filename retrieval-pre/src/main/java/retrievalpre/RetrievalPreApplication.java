package retrievalpre;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import retrievalpre.config.QueryProperties;

/** Story 3: pre-retrieval. */
@SpringBootApplication
@EnableConfigurationProperties(QueryProperties.class)
public class RetrievalPreApplication {
    public static void main(String[] args) {
        SpringApplication.run(RetrievalPreApplication.class, args);
    }
}
