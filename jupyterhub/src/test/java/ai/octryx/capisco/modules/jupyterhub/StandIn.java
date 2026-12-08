package ai.octryx.capisco.modules.jupyterhub;

import ai.octryx.capisco.moduleapi.connector.AuthMode;
import ai.octryx.capisco.moduleapi.connector.ConnectorResponse;
import ai.octryx.capisco.moduleapi.connector.ConnectorTarget;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** A stand-in HTTP service: answers per "METHOD path?query" (404 otherwise) and records every request with its body. */
abstract class StandIn {

    record Answer(int status, String body) {}

    HttpServer server;
    String base;
    final Map<String, Answer> answers = new ConcurrentHashMap<>();
    final List<String> requests = new CopyOnWriteArrayList<>();
    final List<String> bodies = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    final Map<String, java.util.Deque<String>> sequences = new ConcurrentHashMap<>();

    void answer(String request, int status, String body) {
        answers.put(request, new Answer(status, body));
    }

    /** 200 answers given in this order, the last one repeated. */
    void answers(String request, String... bodies) {
        sequences.put(request, new java.util.ArrayDeque<>(List.of(bodies)));
    }

    private void handle(HttpExchange ex) throws java.io.IOException {
        String raw = ex.getRequestURI().getRawQuery();
        String key = ex.getRequestMethod() + " " + ex.getRequestURI().getRawPath() + (raw == null ? "" : "?" + raw);
        requests.add(key);
        bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        var seq = sequences.get(key);
        Answer a = seq != null ? new Answer(200, seq.size() > 1 ? seq.poll() : seq.peek())
                : answers.getOrDefault(key, new Answer(404, "{\"message\":\"Not found\"}"));
        byte[] body = a.body().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(a.status(), body.length == 0 ? -1 : body.length);
        if (body.length > 0) ex.getResponseBody().write(body);
        ex.close();
    }

    ConnectorTarget target() {
        HttpClient client = HttpClient.newHttpClient();
        return new ConnectorTarget() {
            @Override public String targetRef() { return "platform"; }
            @Override public AuthMode authMode() { return AuthMode.BEARER_FILE; }
            @Override public List<Map<String, Object>> operations() { return List.of(); }
            @Override public ConnectorResponse send(String method, String path, byte[] body, String authorization) { return send(method, path, body); }

            @Override
            public ConnectorResponse send(String method, String path, byte[] body) {
                var publisher = body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body);
                var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(3)).method(method, publisher);
                try {
                    var r = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
                    return new ConnectorResponse(r.statusCode(), "application/json", r.body());
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
    }
}
