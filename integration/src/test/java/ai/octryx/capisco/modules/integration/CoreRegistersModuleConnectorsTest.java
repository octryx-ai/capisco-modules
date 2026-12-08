package ai.octryx.capisco.modules.integration;

import ai.octryx.capisco.connector.ConnectorContract.TargetConfig;
import ai.octryx.capisco.connector.ConnectorHttp;
import ai.octryx.capisco.connector.ConnectorRegistry;
import ai.octryx.capisco.connector.ModuleConnectors;
import ai.octryx.capisco.connector.rest.RestConnector;
import ai.octryx.capisco.moduleapi.ModuleTenantKeyKind;
import ai.octryx.capisco.moduleapi.ModuleTenantScope;
import ai.octryx.capisco.moduleapi.TenantDirectory;
import ai.octryx.capisco.moduleapi.TenantInfo;
import ai.octryx.capisco.moduleapi.connector.ConnectorHost;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The core with the module jars on its class path: Capisco's own discovery ({@link ModuleConnectors}, ServiceLoader)
 * finds the Prometheus provider, the registry registers the connector type next to the core's REST connector, and a
 * target of that type answers through the core's HTTP access, policy and surfaces.
 */
class CoreRegistersModuleConnectorsTest {

    HttpServer server;
    String base;
    final List<String> queries = new CopyOnWriteArrayList<>();
    Optional<Set<String>> visible = Optional.empty();

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/query", ex -> {
            queries.add(ex.getRequestURI().getRawQuery());
            byte[] body = ("{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":["
                    + "{\"metric\":{\"__name__\":\"up\",\"tenant\":\"tenant-b\",\"job\":\"app\"},\"value\":[1793786400,\"1\"]}]}}")
                    .getBytes(StandardCharsets.UTF_8);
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
    }

    /** What Capisco hands a module (in the running core: tenant scope service, tenant directory, Spring settings). */
    ConnectorHost host() {
        ModuleTenantScope scope = new ModuleTenantScope() {
            @Override public Optional<Set<String>> visibleTenantKeys(ModuleTenantKeyKind kind) { return visible; }
            @Override public boolean unrestricted() { return visible.isEmpty(); }
        };
        TenantDirectory tenants = () -> List.of(new TenantInfo(1L, "Tenant B", null, Map.of(), "tenant-b"));
        return new ConnectorHost() {
            @Override public ModuleTenantScope tenantScope() { return scope; }
            @Override public TenantDirectory tenants() { return tenants; }
            @Override public Optional<String> setting(String name) { return Optional.empty(); }
            @Override public Optional<List<String>> settingList(String name) {
                return "prometheus.tenant-metrics".equals(name) ? Optional.of(List.of("up")) : Optional.empty();
            }
        };
    }

    ConnectorRegistry registry() {
        var modules = new ModuleConnectors(host(), getClass().getClassLoader());
        var target = new TargetConfig("app-metrics", "prometheus", "App metrics", "TEST", base, null, List.of("USER"), List.of(),
                List.of());
        return new ConnectorRegistry(ConnectorRegistry.withModules(List.of(new RestConnector()), modules), List.of(target),
                List.of(), true, new ConnectorHttp(Duration.ofSeconds(1), Duration.ofSeconds(2), 1 << 20), (a, id, d) -> { });
    }

    @Test
    @DisplayName("The core discovers the module jar's provider and registers the prometheus connector type")
    void registersTheConnectorType() {
        var registry = registry();
        assertEquals(Set.of("prometheus", "loki", "tempo", "search", "rest"), registry.connectorIds());
        var type = registry.catalogue().connectors().stream().filter(c -> c.id().equals("prometheus")).findFirst().orElseThrow();
        assertEquals("Prometheus (PromQL, read-only)", type.label());
        assertEquals(List.of("instant", "table", "range"), type.fixedOperations().stream().map(f -> f.id()).toList());
        assertNull(registry.catalogue().targets().getFirst().problem(), "the target of the module type is usable");
    }

    @Test
    @DisplayName("Its operations are page providers of the core and read through the core's HTTP access")
    void readsThroughTheCore() {
        var registry = registry();
        var ids = new ArrayList<String>();
        registry.providers().forEach(p -> ids.add(p.id()));
        assertEquals(List.of("connector.app-metrics.instant", "connector.app-metrics.range", "connector.app-metrics.table"),
                ids.stream().sorted().toList());
        assertEquals(Set.of("query"), registry.provider("connector.app-metrics.table").orElseThrow().pinnedParams());

        visible = Optional.of(Set.of("tenant-b"));
        var rows = registry.readTrusted("connector.app-metrics.table", Map.of("query", "up"), 10).rows();
        assertEquals(1, rows.size());
        assertEquals("Tenant B", rows.getFirst().get("tenantName"), "tenant names from the core's directory");
        assertTrue(queries.getLast().contains("query=up%7Btenant%3D%22tenant-b%22%7D"),
                "a tenant-scoped caller's query carries the tenant matcher: " + queries.getLast());

        var host = registry.readAsHost("app-metrics", "table", Map.of("query", "ALERTS{alertstate=\"firing\"}"), 10);
        assertEquals(1, host.rows().size());
        assertFalse(queries.getLast().contains("extra_filters"), "the host's own read (alert poller) is unfiltered");
    }
}
