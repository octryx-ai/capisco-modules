package ai.octryx.capisco.modules.tempo;

import ai.octryx.capisco.moduleapi.connector.AuthMode;
import ai.octryx.capisco.moduleapi.connector.ConnectorResponse;
import ai.octryx.capisco.moduleapi.connector.ConnectorTarget;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/** A stand-in of Tempo's HTTP API that records every request (path, query values, org id) and answers a set body. */
abstract class StandInTempo {

    HttpServer server;
    String base;
    final List<String> paths = new CopyOnWriteArrayList<>();
    final List<Map<String, String>> queries = new CopyOnWriteArrayList<>();
    final List<String> orgIds = new CopyOnWriteArrayList<>();
    volatile String answer = "{\"traces\":[]}";
    // one answer per path prefix, else {@link #answer}
    final Map<String, String> answers = new java.util.concurrent.ConcurrentHashMap<>();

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

    private void handle(HttpExchange ex) throws java.io.IOException {
        paths.add(ex.getRequestURI().getRawPath());
        orgIds.add(String.valueOf(ex.getRequestHeaders().getFirst("X-Scope-OrgID")));
        var params = new LinkedHashMap<String, String>();
        String raw = ex.getRequestURI().getRawQuery();
        for (String pair : raw == null ? new String[0] : raw.split("&")) {
            int eq = pair.indexOf('=');
            params.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8), URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        queries.add(params);
        String path = ex.getRequestURI().getRawPath();
        String chosen = answers.entrySet().stream().filter(e -> path.startsWith(e.getKey()))
                .map(Map.Entry::getValue).findFirst().orElse(answer);
        if (path.startsWith("/api/search") && params.getOrDefault("q", "").contains("status = error") && answers.containsKey("errors")) {
            chosen = answers.get("errors");
        }
        int status = chosen.equals("404") ? 404 : 200;
        byte[] body = (status == 404 ? "{}" : chosen).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, body.length);
        ex.getResponseBody().write(body);
        ex.close();
    }

    ConnectorTarget target() {
        HttpClient client = HttpClient.newHttpClient();
        return new ConnectorTarget() {
            @Override public String targetRef() { return "shop-traces"; }
            @Override public AuthMode authMode() { return AuthMode.NONE; }
            @Override public List<Map<String, Object>> operations() { return List.of(); }
            @Override public ConnectorResponse send(String method, String path, byte[] body) { return sendWithHeaders(method, path, body, Map.of()); }
            @Override public ConnectorResponse send(String method, String path, byte[] body, String authorization) { return send(method, path, body); }

            @Override
            public ConnectorResponse sendWithHeaders(String method, String path, byte[] body, Map<String, String> headers) {
                var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(3)).GET();
                headers.forEach(request::header);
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
