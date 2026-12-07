package retrievalpost.rerank;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The HTTP contract of {@code POST /rerank}, against a local fake server. */
class TeiRerankerTest {

    private HttpServer server;
    private volatile int status = 200;
    private volatile String sent;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/rerank", exchange -> {
            sent = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] body = "[{\"index\":1,\"score\":0.9},{\"index\":0,\"score\":0.1}]".getBytes(StandardCharsets.UTF_8);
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

    private TeiReranker reranker() {
        return new TeiReranker("http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(5));
    }

    @Test
    void sendsQueryAndTextsAndReadsTheScores() {
        List<Reranker.Score> scores = reranker().score("what is GDPR", List.of("first", "second"));

        assertThat(scores).containsExactly(new Reranker.Score(1, 0.9), new Reranker.Score(0, 0.1));
        assertThat(sent).contains("\"query\":\"what is GDPR\"", "\"texts\":[\"first\",\"second\"]",
                "\"truncate\":true");
    }

    @Test
    void failsOnAServerError() {
        status = 503;

        assertThatThrownBy(() -> reranker().score("q", List.of("a", "b"))).isInstanceOf(RuntimeException.class);
    }
}
