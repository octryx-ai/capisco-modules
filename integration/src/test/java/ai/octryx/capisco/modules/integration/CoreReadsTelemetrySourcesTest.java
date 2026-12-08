package ai.octryx.capisco.modules.integration;

import ai.octryx.capisco.connector.ConnectorContract.TargetConfig;
import ai.octryx.capisco.connector.ConnectorHttp;
import ai.octryx.capisco.connector.ConnectorRegistry;
import ai.octryx.capisco.connector.ModuleConnectors;
import ai.octryx.capisco.connector.rest.RestConnector;
import ai.octryx.capisco.moduleapi.ModuleTenantKeyKind;
import ai.octryx.capisco.moduleapi.ModuleTenantScope;
import ai.octryx.capisco.moduleapi.TenantInfo;
import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.connector.ConnectorHost;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryQuery;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryShape;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The telemetry modules in the real core: discovered and registered, their readers handed out by the core's registry
 * only to callers with the target's read role, and each read leaving through the core's HTTP access with the tenant.
 */
class CoreReadsTelemetrySourcesTest {

    HttpServer server;
    String base;
    final List<String> requests = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            requests.add(ex.getRequestURI().getRawPath() + "?" + ex.getRequestURI().getRawQuery());
            String path = ex.getRequestURI().getRawPath();
            String answer = path.startsWith("/loki") ? "{\"status\":\"success\",\"data\":{\"resultType\":\"streams\",\"result\":[]}}"
                    : path.startsWith("/api/search") ? "{\"traces\":[]}" : "{\"hits\":{\"hits\":[]}}";
            byte[] body = answer.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        SecurityContextHolder.clearContext();
    }

    ConnectorRegistry registry() {
        ModuleTenantScope scope = new ModuleTenantScope() {
            @Override public Optional<Set<String>> visibleTenantKeys(ModuleTenantKeyKind kind) { return Optional.of(Set.of("fernhill-eu")); }
            @Override public boolean unrestricted() { return false; }
        };
        ConnectorHost host = new ConnectorHost() {
            @Override public ModuleTenantScope tenantScope() { return scope; }
            @Override public ai.octryx.capisco.moduleapi.TenantDirectory tenants() {
                return () -> List.of(new TenantInfo(2L, "Fernhill EU", null, Map.of(), "fernhill-eu"));
            }
            @Override public Optional<String> setting(String name) { return Optional.empty(); }
            @Override public Optional<List<String>> settingList(String name) { return Optional.empty(); }
        };
        var targets = List.of("loki", "tempo", "search").stream()
                .map(type -> new TargetConfig("shop-" + type, type, "Shop " + type, "TEST", base, null, List.of("OPERATIONS"), List.of(), List.of()))
                .toList();
        return new ConnectorRegistry(ConnectorRegistry.withModules(List.of(new RestConnector()), new ModuleConnectors(host, getClass().getClassLoader())),
                targets, List.of(), true, new ConnectorHttp(Duration.ofSeconds(1), Duration.ofSeconds(2), 1 << 20), (a, id, d) -> { });
    }

    private static TelemetryQuery window() {
        Instant to = Instant.parse("2026-12-08T10:00:00Z");
        return new TelemetryQuery(to.minus(Duration.ofHours(1)), to, null, Map.of(), Map.of(), null, null, null, 10);
    }

    @Test
    @DisplayName("Each telemetry target gives a reader of its shape, and its reads carry the caller's tenant")
    void readersComeFromTheRegistry() {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("ops.eu", "x", "ROLE_OPERATIONS"));
        var registry = registry();
        assertNull(registry.catalogue().targets().stream().filter(t -> t.problem() != null).findFirst().orElse(null),
                "every telemetry target is usable");

        var loki = registry.telemetry("shop-loki").orElseThrow();
        assertEquals(Set.of(TelemetryShape.LOGS), loki.shapes());
        loki.logs(window());
        assertTrue(requests.getLast().contains("tenant%3D%22fernhill-eu%22"), requests.getLast());

        var tempo = registry.telemetry("shop-tempo").orElseThrow();
        assertEquals(Set.of(TelemetryShape.SPANS), tempo.shapes());
        tempo.traces(window());
        assertTrue(requests.getLast().contains("resource.tenant.id"), requests.getLast());

        var search = registry.telemetry("shop-search").orElseThrow();
        assertEquals(Set.of(TelemetryShape.LOGS), search.shapes());
        search.logs(window());
        assertTrue(requests.getLast().startsWith("/logs-*/_search"), requests.getLast());
        assertTrue(registry.telemetry("shop-unknown").isEmpty());
    }

    @Test
    @DisplayName("A caller without the target's read role gets no reader")
    void theReadRoleIsChecked() {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("someone", "x", "ROLE_USER"));
        assertThrows(ConnectorException.class, () -> registry().telemetry("shop-loki"));
        assertTrue(requests.isEmpty());
    }
}
