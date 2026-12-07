package ingestdynamic;

import ingestdynamic.config.DynamicIngestProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/** Story 2: dynamic ingestion. */
@SpringBootApplication
@EnableConfigurationProperties(DynamicIngestProperties.class)
public class IngestDynamicApplication {
    public static void main(String[] args) {
        SpringApplication.run(IngestDynamicApplication.class, args);
    }
}
