package ai.octryx.capisco.modules.prometheus;

import ai.octryx.capisco.moduleapi.ModuleTenantKeyKind;
import ai.octryx.capisco.moduleapi.ModuleTenantScope;
import ai.octryx.capisco.moduleapi.TenantInfo;
import ai.octryx.capisco.moduleapi.connector.ConnectorCall;
import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.connector.ConnectorHost;
import ai.octryx.capisco.moduleapi.connector.ConnectorOperation;
import ai.octryx.capisco.moduleapi.connector.ConnectorProvider;
import ai.octryx.capisco.moduleapi.connector.ConnectorRows;
import ai.octryx.capisco.moduleapi.connector.OperationKind;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** A stand-in of the store's HTTP query API that records every request, and the connector bound to it. */
abstract class StandInStore {

    static final Instant NOW = Instant.parse("2026-11-04T10:00:07Z");

    HttpServer server;
    String base;
    final List<Map<String, List<String>>> queries = new CopyOnWriteArrayList<>();
    final List<String> paths = new CopyOnWriteArrayList<>();
    final List<String> auth = new CopyOnWriteArrayList<>();
    volatile String answer;
    volatile int status = 200;
    PrometheusConnector.Scope scope;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        answer = vector();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    void handle(HttpExchange ex) throws java.io.IOException {
        paths.add(ex.getRequestURI().getRawPath());
        auth.add(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
        var params = new LinkedHashMap<String, List<String>>();
        String raw = ex.getRequestURI().getRawQuery();
        for (String pair : raw == null ? new String[0] : raw.split("&")) {
            int eq = pair.indexOf('=');
            String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
            String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            params.computeIfAbsent(k, x -> new ArrayList<>()).add(v);
        }
        queries.add(params);
        byte[] body = answer.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, body.length);
        ex.getResponseBody().write(body);
        ex.close();
    }

    static String vector() {
        return "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":["
                + "{\"metric\":{\"__name__\":\"http_requests_total\",\"tenant\":\"tenant-a\",\"code\":\"200\",\"email\":\"user@example.com\"},\"value\":[1793786400,\"1\"]},"
                + "{\"metric\":{\"tenant\":\"tenant-b\",\"code\":\"500\"},\"value\":[1793786400,\"NaN\"]}]}}";
    }

    static String matrix() {
        return "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":["
                + "{\"metric\":{\"tenant\":\"tenant-b\",\"status\":\"500\"},\"values\":[[1793786400,\"0.5\"],[1793787000,\"+Inf\"]]},"
                + "{\"metric\":{\"tenant\":\"tenant-a\",\"status\":\"200\"},\"values\":[[1793786400,\"12.25\"]]}]}}";
    }

    PrometheusConnector connector(int maxSeries, int maxPoints, long cacheMs) {
        return new PrometheusConnector(() -> scope.visibleTenantKeys(), key -> Map.of("tenant-b", "Tenant B", "tenant-a", "Tenant A").get(key),
                maxSeries, maxPoints, 8, cacheMs, Clock.fixed(NOW, ZoneOffset.UTC), List.of("app_*", "http_*", "up", "x"));
    }

    /** The connector bound to the stand-in target, as the host binds it: operation id -> operation. */
    final class Bound {
        final StandInTarget target;
        final Map<String, ConnectorOperation> ops = new LinkedHashMap<>();

        Bound(PrometheusConnector c, StandInTarget target) {
            this.target = target;
            for (var op : c.operations(target)) ops.put(op.id(), op);
        }

        ConnectorRows read(String op, Map<String, String> params, int limit) {
            return ops.get(op).read(new ConnectorCall(target, params, limit));
        }

        ConnectorRows readAsHost(String op, Map<String, String> params) {
            return ops.get(op).read(new ConnectorCall(target, params, 1000, true));
        }
    }

    Bound registry(PrometheusConnector c, String authorization) {
        return new Bound(c, new StandInTarget("app-metrics", base, authorization, List.of()));
    }

    ConnectorRows read(Bound r, String op, Map<String, String> params) {
        return r.read(op, params, 1000);
    }
}
