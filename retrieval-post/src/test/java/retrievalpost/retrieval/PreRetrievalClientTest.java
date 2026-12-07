package retrievalpost.retrieval;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.util.LinkedMultiValueMap;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PreRetrievalClientTest {

    private static final String OK = "{\"original\":\"q\",\"normalized\":\"q\",\"tenant\":\"upt\",\"filter\":null,"
            + "\"versions\":\"latest\",\"results\":[{\"id\":\"1\",\"score\":0.8,\"text\":\"t\",\"metadata\":{\"page\":3}}]}";

    private HttpServer server;
    private volatile int status = 200;
    private volatile String answer = OK;
    private volatile String query;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/search", exchange -> {
            query = exchange.getRequestURI().getRawQuery();
            byte[] body = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private Candidates search(String q, String filter) {
        var params = new LinkedMultiValueMap<String, String>();
        params.add("q", q);
        params.add("filter", filter);
        return new PreRetrievalClient("http://127.0.0.1:" + server.getAddress().getPort() + "/",
                Duration.ofSeconds(5)).search(params, 20);
    }

    @Test
    void passesParametersUnchangedAndAsksForTopN() {
        Candidates found = search("A+B & {C}", "source:eq:a\\|b|page:lte:3");

        assertThat(URLDecoder.decode(query, StandardCharsets.UTF_8))
                .isEqualTo("q=A+B & {C}&filter=source:eq:a\\|b|page:lte:3&limit=20");
        assertThat(query).contains("A%2BB", "%26");
        assertThat(found.versions()).isEqualTo("latest");
        assertThat(found.results()).singleElement().satisfies(hit -> {
            assertThat(hit.score()).isEqualTo(0.8);
            assertThat(hit.metadata()).containsEntry("page", 3);
        });
    }

    @Test
    void handsBackARejection() {
        status = 400;
        answer = "{\"detail\":\"Unknown field\"}";

        assertThatThrownBy(() -> search("q", "x:eq:1"))
                .isInstanceOfSatisfying(SearchRejectedException.class, e -> {
                    assertThat(e.status()).isEqualTo(400);
                    assertThat(e.body()).contains("Unknown field");
                });
    }

    @Test
    void reportsAServerErrorAsUnavailable() {
        status = 500;

        assertThatThrownBy(() -> search("q", "")).isInstanceOf(SearchUnavailableException.class);
    }
}
