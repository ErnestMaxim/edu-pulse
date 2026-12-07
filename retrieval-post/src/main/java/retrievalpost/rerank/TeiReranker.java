package retrievalpost.rerank;

import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

/**
 * A cross-encoder served by Hugging Face Text Embeddings Inference ({@code POST /rerank}). The model and its
 * revision are chosen when that server starts (docker-compose.yml).
 */
public class TeiReranker implements Reranker {

    private final RestClient client;

    public TeiReranker(String baseUrl, Duration timeout) {
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(2))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(timeout);
        this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    @Override
    public List<Score> score(String query, List<String> texts) {
        // truncate: a chunk longer than the model's input is cut instead of rejected.
        Score[] scores = client.post()
                .uri("/rerank")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new Request(query, texts, true))
                .retrieve()
                .body(Score[].class);
        if (scores == null) {
            throw new IllegalStateException("Empty answer from the reranker");
        }
        return Arrays.asList(scores);
    }

    record Request(String query, List<String> texts, boolean truncate) {
    }
}
