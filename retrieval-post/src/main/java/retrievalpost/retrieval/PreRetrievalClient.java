package retrievalpost.retrieval;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Calls retrieval-pre, so normalization, filtering and tenant scoping stay in one place. */
public class PreRetrievalClient implements CandidateSource {

    private final String baseUrl;
    private final RestClient client;

    public PreRetrievalClient(String baseUrl, Duration timeout) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(2))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(timeout);
        this.client = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public Candidates search(MultiValueMap<String, String> params, int limit) {
        // Encoded here: filters may contain |, +, & or braces, which must arrive as they were sent.
        List<String> query = new ArrayList<>();
        params.forEach((name, values) -> values.forEach(value -> query.add(encode(name) + "=" + encode(value))));
        query.add("limit=" + limit);
        URI uri = URI.create(baseUrl + "/search?" + String.join("&", query));
        try {
            Candidates candidates = client.get().uri(uri).retrieve().body(Candidates.class);
            if (candidates == null || candidates.results() == null) {
                throw new SearchUnavailableException(new IllegalStateException("Empty answer from retrieval-pre"));
            }
            return candidates;
        } catch (HttpClientErrorException e) {
            throw new SearchRejectedException(e.getStatusCode().value(), e.getResponseBodyAsString(StandardCharsets.UTF_8));
        } catch (RestClientException e) {
            throw new SearchUnavailableException(e);
        }
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
