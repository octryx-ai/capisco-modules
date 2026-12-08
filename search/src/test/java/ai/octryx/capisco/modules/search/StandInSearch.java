package ai.octryx.capisco.modules.search;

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

/** A stand-in of the search API that records every request (method, path, body) and answers a set body. */
abstract class StandInSearch {

    HttpServer server;
    String base;
    final List<String> paths = new CopyOnWriteArrayList<>();
    final List<Map<String, String>> queries = new CopyOnWriteArrayList<>();
    final List<String> bodies = new CopyOnWriteArrayList<>();
    final List<String> methods = new CopyOnWriteArrayList<>();
    volatile String answer = "{\"hits\":{\"hits\":[]}}";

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
        methods.add(ex.getRequestMethod());
        bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        var params = new LinkedHashMap<String, String>();
        String raw = ex.getRequestURI().getRawQuery();
        for (String pair : raw == null ? new String[0] : raw.split("&")) {
            int eq = pair.indexOf('=');
            params.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8), URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        queries.add(params);
        byte[] body = answer.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, body.length);
        ex.getResponseBody().write(body);
        ex.close();
    }

    ConnectorTarget target() {
        HttpClient client = HttpClient.newHttpClient();
        return new ConnectorTarget() {
            @Override public String targetRef() { return "shop-search"; }
            @Override public AuthMode authMode() { return AuthMode.NONE; }
            @Override public List<Map<String, Object>> operations() { return List.of(); }
            @Override public ConnectorResponse send(String method, String path, byte[] body) { return sendWithHeaders(method, path, body, Map.of()); }
            @Override public ConnectorResponse send(String method, String path, byte[] body, String authorization) { return send(method, path, body); }

            @Override
            public ConnectorResponse sendWithHeaders(String method, String path, byte[] body, Map<String, String> headers) {
                var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(3))
                        .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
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
