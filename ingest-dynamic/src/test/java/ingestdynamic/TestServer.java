package ingestdynamic;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * A local HTTP server for tests. Unknown paths answer 404. Plain http, so the fetcher under test runs with
 * {@code httpsOnly = false}; the https rule itself is tested separately.
 */
public final class TestServer implements AutoCloseable {

    /** A request the server received. */
    public record Received(String path, Headers headers) {
    }

    private final HttpServer server;
    private final Map<String, Consumer<HttpExchange>> routes = new ConcurrentHashMap<>();
    private final List<Received> received = new CopyOnWriteArrayList<>();

    public TestServer() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", exchange -> {
            String key = exchange.getRequestURI().getRawPath()
                    + (exchange.getRequestURI().getRawQuery() == null ? "" : "?" + exchange.getRequestURI().getRawQuery());
            received.add(new Received(key, exchange.getRequestHeaders()));
            Consumer<HttpExchange> route = routes.getOrDefault(key, routes.get(exchange.getRequestURI().getRawPath()));
            try (exchange) {
                if (route == null) {
                    respond(exchange, 404, "text/plain", "Not Found".getBytes(StandardCharsets.UTF_8));
                } else {
                    route.accept(exchange);
                }
            }
        });
        server.start();
    }

    /** {@code http://localhost:<port>} */
    public URI base() {
        return URI.create("http://localhost:" + server.getAddress().getPort());
    }

    /** Same server through another host name, for cross-host redirects. */
    public URI baseByIp() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    public URI url(String path) {
        return base().resolve(path);
    }

    public TestServer serve(String path, String contentType, byte[] body) {
        routes.put(path, ex -> respond(ex, 200, contentType, body));
        return this;
    }

    public TestServer serve(String path, String contentType, String body) {
        return serve(path, contentType, body.getBytes(StandardCharsets.UTF_8));
    }

    public TestServer status(String path, int status) {
        routes.put(path, ex -> respond(ex, status, "text/plain", ("Status " + status).getBytes(StandardCharsets.UTF_8)));
        return this;
    }

    public TestServer redirect(String path, String location) {
        routes.put(path, ex -> {
            ex.getResponseHeaders().add("Location", location);
            respond(ex, 302, "text/plain", new byte[0]);
        });
        return this;
    }

    /** Waits {@code millis} before answering. */
    public TestServer slow(String path, long millis) {
        routes.put(path, ex -> {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(ex, 200, "text/plain", "late".getBytes(StandardCharsets.UTF_8));
        });
        return this;
    }

    public List<Received> received() {
        return List.copyOf(received);
    }

    private static void respond(HttpExchange ex, int status, String contentType, byte[] body) {
        try {
            ex.getResponseHeaders().add("Content-Type", contentType);
            ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            if (body.length > 0) {
                try (OutputStream out = ex.getResponseBody()) {
                    out.write(body);
                }
            }
        } catch (IOException e) {
            // the client went away (timeout tests)
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
