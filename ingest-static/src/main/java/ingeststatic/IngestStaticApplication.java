package ingeststatic;

import ingeststatic.config.IngestProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(IngestProperties.class)
public class IngestStaticApplication {
    public static void main(String[] args) {
        SpringApplication.run(IngestStaticApplication.class, args);
    }
}
