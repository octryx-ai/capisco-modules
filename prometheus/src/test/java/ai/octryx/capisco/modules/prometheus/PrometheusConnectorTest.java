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

/**
 * The PromQL connector against a stand-in of the store's HTTP query API: the tenant matcher in the query of EVERY
 * request of a restricted caller (and none for an unrestricted caller or the host's own read), refusal without a tenant before
 * anything is sent, narrowing never widening, the result mapping of the three operations, caps, errors and the shared
 * cache keyed by scope. Rights, policy and credentials are the host's (tested in the core); here the target is a
 * plain stand-in ({@link StandInTarget}).
 */
class PrometheusConnectorTest extends StandInStore {

    // ---------------------------------------------------------------- tenant separation

    @Test
    void wholeRangeStepIsOneInstantQueryWithTheRangeAsWindow() {
        scope = Optional::empty;
        answer = vector();
        var r = registry(connector(200, 1500, 0), null);
        var rows = read(r, "range", Map.of("query", "sum by (tenant) (increase(app_requests_total[$__range]))", "range", "7d",
                "step", "range")).rows();
        assertEquals(2, rows.size());
        assertEquals("/api/v1/query", paths.get(paths.size() - 1));
        var q = queries.get(queries.size() - 1);
        assertEquals(String.valueOf(NOW.getEpochSecond()), q.get("time").get(0));
        assertEquals("sum by (tenant) (increase(app_requests_total[7d]))", q.get("query").get(0));
    }

    @Test
    void rangeVariableIsCheckedAfterItIsFilledIn() {
        scope = () -> Optional.of(Set.of("tenant-b"));
        answer = matrix();
        var r = registry(connector(200, 1500, 0), null);
        read(r, "range", Map.of("query", "sum(increase(app_requests_total[$__range]))", "range", "15m"));
        assertEquals("sum(increase(app_requests_total{tenant=\"tenant-b\"}[15m]))", queries.get(queries.size() - 1).get("query").get(0));
        int sent = queries.size();
        assertThrows(RuntimeException.class, () -> read(r, "range",
                Map.of("query", "sum(increase(app_requests_total[$__range]))", "range", "7d] or up[1m")));
        assertEquals(sent, queries.size());
    }

    @Test
    void tenantCallerNamingAnOperationsMetricIsRefusedBeforeAnythingIsSent() {
        scope = () -> Optional.of(Set.of("tenant-b"));
        var r = registry(connector(200, 1500, 0), null);
        assertThrows(RuntimeException.class, () -> read(r, "table", Map.of("query", "ALERTS{alertstate=\"firing\"}")));
        assertThrows(RuntimeException.class, () -> read(r, "table", Map.of("query", "{tenant=\"tenant-b\"}")));
        assertTrue(queries.isEmpty());
        scope = Optional::empty; // an unrestricted caller reads every metric
        read(r, "table", Map.of("query", "ALERTS{alertstate=\"firing\"}"));
        assertEquals(1, queries.size());
    }

    @Test
    void restrictedCallerGetsTheTenantMatcherInTheQueryOnEveryOperation() {
        scope = () -> Optional.of(Set.of("tenant-a", "tenant-b"));
        var r = registry(connector(200, 1500, 0), null);
        read(r, "table", Map.of("query", "http_requests_total == 1"));
        answer = "{\"status\":\"success\",\"data\":{\"resultType\":\"scalar\",\"result\":[1793786400,\"3\"]}}";
        read(r, "instant", Map.of("query", "sum(rate(app_requests_total[5m]))"));
        answer = matrix();
        read(r, "range", Map.of("query", "sum by (tenant) (rate(app_requests_total[5m]))", "range", "24h"));
        assertEquals(3, queries.size());
        String m = "tenant=~\"^(tenant-a|tenant-b)$\"";
        assertEquals(List.of("http_requests_total{" + m + "} == 1", "sum(rate(app_requests_total{" + m + "}[5m]))",
                "sum by (tenant) (rate(app_requests_total{" + m + "}[5m]))"),
                queries.stream().map(q -> q.get("query").getFirst()).toList(), "the matcher is in the query itself");
        for (var q : queries) {
            assertEquals(List.of("{" + m + "}"), q.get("extra_filters[]"), "one extra filter, keys sorted: " + q);
            assertNull(q.get("extra_label"));
        }
        assertEquals(List.of("/api/v1/query", "/api/v1/query", "/api/v1/query_range"), paths);
    }

    @Test
    void unrestrictedCallerReadsUnfiltered() {
        scope = Optional::empty;
        var r = registry(connector(200, 1500, 0), null);
        read(r, "table", Map.of("query", "up"));
        assertNull(queries.getFirst().get("extra_filters[]"));
        assertEquals("up", queries.getFirst().get("query").getFirst(), "an unrestricted query is sent as written");
    }

    @Test
    void callerWithoutTenantIsRefusedBeforeAnythingIsSent() {
        var r = registry(connector(200, 1500, 0), null);
        for (PrometheusConnector.Scope s : List.<PrometheusConnector.Scope>of(
                () -> { throw new IllegalStateException("no tenant assigned"); },
                () -> { throw new SecurityException("no session"); },
                () -> Optional.of(Set.of()),
                () -> Optional.of(Set.of("bad key|.*")),
                () -> null)) {
            scope = s;
            var e = assertThrows(ConnectorException.class, () -> read(r, "table", Map.of("query", "up")));
            assertEquals("noTenant", e.code());
        }
        assertTrue(queries.isEmpty(), "nothing may reach the store");
    }

    @Test
    void tenantParameterNarrowsButNeverWidens() {
        scope = () -> Optional.of(Set.of("tenant-b", "tenant-a"));
        var r = registry(connector(200, 1500, 0), null);
        read(r, "table", Map.of("query", "up", "tenant", "tenant-a"));
        assertEquals(List.of("{tenant=\"tenant-a\"}"), queries.getLast().get("extra_filters[]"));
        assertEquals("up{tenant=\"tenant-a\"}", queries.getLast().get("query").getFirst());
        read(r, "table", Map.of("query", "up", "tenant", "all"));
        assertEquals(List.of("{tenant=~\"^(tenant-a|tenant-b)$\"}"), queries.getLast().get("extra_filters[]"));
        int before = queries.size();
        var denied = assertThrows(ConnectorException.class, () -> read(r, "table", Map.of("query", "up", "tenant", "tenant-z")));
        assertEquals("denied", denied.code());
        var injected = assertThrows(ConnectorException.class, () -> read(r, "table", Map.of("query", "up", "tenant", "tenant-b\"}|{tenant=~\".*")));
        assertEquals("invalidParams", injected.code());
        assertEquals(before, queries.size());
        // an unrestricted caller may narrow to any tenant
        scope = Optional::empty;
        read(r, "table", Map.of("query", "up", "tenant", "tenant-z"));
        assertEquals("up{tenant=\"tenant-z\"}", queries.getLast().get("query").getFirst());
    }

    @Test
    void cacheIsSharedOnlyWithinTheSameScope() {
        scope = () -> Optional.of(Set.of("tenant-b"));
        var r = registry(connector(200, 1500, 60_000), null);
        read(r, "table", Map.of("query", "up"));
        read(r, "table", Map.of("query", "up"));
        assertEquals(1, queries.size());
        scope = () -> Optional.of(Set.of("tenant-a"));
        read(r, "table", Map.of("query", "up"));
        assertEquals(2, queries.size(), "another tenant scope never gets the cached answer");
        assertEquals("up{tenant=\"tenant-a\"}", queries.getLast().get("query").getFirst());
    }

    // ---------------------------------------------------------------- mapping

    @Test
    void tableMapsSeriesToRowsWithAllowedLabelsOnly() {
        scope = Optional::empty;
        var rows = read(registry(connector(200, 1500, 0), null), "table", Map.of("query", "http_requests_total")).rows();
        assertEquals(2, rows.size());
        var tenantB = rows.stream().filter(x -> "tenant-a".equals(x.get("tenant"))).findFirst().orElseThrow();
        assertEquals(1.0, tenantB.get("value"));
        assertEquals("Tenant A", tenantB.get("tenantName"));
        assertEquals("Tenant A · 200", tenantB.get("series"));
        assertEquals("http_requests_total", tenantB.get("metric"));
        assertEquals("2026-11-04T10:00:00Z", tenantB.get("time"));
        assertFalse(tenantB.containsKey("email"), "labels outside the contract never leave the connector");
        var tenantA = rows.stream().filter(x -> "tenant-b".equals(x.get("tenant"))).findFirst().orElseThrow();
        assertNull(tenantA.get("value"), "NaN is no number");
        var declared = new HashSet<String>();
        connector(200, 1500, 0).labelColumns().forEach(c -> declared.add(c.name()));
        rows.forEach(row -> assertTrue(declared.containsAll(row.keySet()), "only declared columns: " + row.keySet()));
    }

    @Test
    void labelAllowListIsConfigurable() {
        assertEquals(List.of("tenant", "job", "instance", "service", "status", "method", "code", "le", "quantile", "pod",
                "alertname", "alertstate", "severity"), PrometheusConnector.labels(null), "the default list, tenant first");
        assertEquals(List.of("tenant", "region"), PrometheusConnector.labels(List.of("region", " ", "tenant")));
        assertThrows(IllegalStateException.class, () -> PrometheusConnector.labels(List.of("__name__")));
        assertThrows(IllegalStateException.class, () -> PrometheusConnector.labels(List.of("bad-name")));
        var many = new java.util.ArrayList<String>();
        for (int i = 0; i < PrometheusConnector.MAX_LABELS; i++) many.add("l" + i);
        assertThrows(IllegalStateException.class, () -> PrometheusConnector.labels(many), "tenant plus 50 is over the limit");

        scope = Optional::empty;
        var only = new PrometheusConnector(() -> scope.visibleTenantKeys(), key -> null, 200, 1500, 8, 0,
                Clock.fixed(NOW, ZoneOffset.UTC), List.of(), List.of("tenant"));
        var rows = read(registry(only, null), "table", Map.of("query", "http_requests_total")).rows();
        rows.forEach(row -> assertFalse(row.containsKey("code"), "a label off the list never leaves the connector"));
    }

    @Test
    void instantIsOneValueAndRefusesSeveral() {
        scope = Optional::empty;
        var r = registry(connector(200, 1500, 0), null);
        var e = assertThrows(ConnectorException.class, () -> read(r, "instant", Map.of("query", "http_requests_total")));
        assertEquals("notSingle", e.code());
        answer = "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":[{\"metric\":{},\"value\":[1793786400,\"42.5\"]}]}}";
        var one = read(r, "instant", Map.of("query", "sum(up)")).rows();
        assertEquals(1, one.size());
        assertEquals(42.5, one.getFirst().get("value"));
        answer = "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":[]}}";
        assertEquals(0, read(r, "instant", Map.of("query", "sum(up)")).rows().size());
        var q = queries.getFirst();
        assertEquals(List.of(String.valueOf(NOW.getEpochSecond())), q.get("time"));
        assertEquals(List.of("8s"), q.get("timeout"));
    }

    @Test
    void rangeIsALongTableWithAnAlignedAutomaticStep() {
        scope = Optional::empty;
        answer = matrix();
        var out = read(registry(connector(200, 1500, 0), null), "range", Map.of("query", "x", "range", "24h"));
        var q = queries.getFirst();
        assertEquals(List.of("600s"), q.get("step"), "24 h / 240 points -> next round step");
        long end = Long.parseLong(q.get("end").getFirst());
        assertEquals(0, end % 600);
        assertEquals(86400, end - Long.parseLong(q.get("start").getFirst()));
        var rows = out.rows();
        assertEquals(3, rows.size());
        assertEquals("2026-11-04T10:00:00Z", rows.get(0).get("time"));
        assertEquals("Tenant A · 200", rows.get(0).get("series"), "by time, then series");
        assertEquals(12.25, rows.get(0).get("value"));
        assertEquals("Tenant B · 500", rows.get(1).get("series"));
        assertEquals(0.5, rows.get(1).get("value"));
        assertEquals("2026-11-04T10:10:00Z", rows.get(2).get("time"));
        assertNull(rows.get(2).get("value"), "+Inf is no number");
        assertTrue(out.description().contains("step=600s"));
    }

    @Test
    void stepIsRaisedToStayBelowThePointCap() {
        scope = Optional::empty;
        answer = matrix();
        read(registry(connector(200, 100, 0), null), "range", Map.of("query", "x", "range", "30d", "step", "15s"));
        long step = Long.parseLong(queries.getFirst().get("step").getFirst().replace("s", ""));
        assertTrue(2_592_000 / step <= 100, "step " + step);
    }

    @Test
    void automaticStepWidensOnceWhenTheRowsExceedThePageLimit() {
        scope = Optional::empty;
        var values = new StringBuilder();
        for (int i = 0; i < 300; i++) values.append(i == 0 ? "" : ",").append("[").append(1793700000 + i * 300).append(",\"1\"]");
        answer = "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"metric\":{\"tenant\":\"tenant-b\"},\"values\":[" + values + "]}]}}";
        var r = registry(connector(200, 1500, 0), null);
        var out = r.read("range", Map.of("query", "x", "range", "24h"), 100);
        assertEquals(2, queries.size());
        assertEquals(List.of("600s"), queries.get(0).get("step"));
        assertEquals(List.of("1800s"), queries.get(1).get("step"));
        assertEquals(100, out.rows().size());
        assertTrue(out.hasMore(), "the stand-in answers the same 300 points again: truncated, said so");
    }

    @Test
    void tooManySeriesIsRefused() {
        scope = Optional::empty;
        var e = assertThrows(ConnectorException.class, () -> read(registry(connector(1, 1500, 0), null), "table", Map.of("query", "x")));
        assertEquals("tooManySeries", e.code());
    }

    @Test
    void rangeVectorInATableIsRefusedWithAHint() {
        scope = Optional::empty;
        answer = matrix();
        var e = assertThrows(ConnectorException.class, () -> read(registry(connector(200, 1500, 0), null), "table", Map.of("query", "x[5m]")));
        assertEquals("unexpectedAnswer", e.code());
    }

    // ---------------------------------------------------------------- store answers, login, surface

    @Test
    void storeErrorsBecomeTranslatableCodes() {
        scope = Optional::empty;
        var r = registry(connector(200, 1500, 0), null);
        status = 422;
        answer = "{\"status\":\"error\",\"errorType\":\"422\",\"error\":\"unknown function foo\"}";
        var e = assertThrows(ConnectorException.class, () -> read(r, "table", Map.of("query", "foo(up)")));
        assertEquals("rejected", e.code());
        assertTrue(e.getMessage().contains("unknown function"));
        status = 401;
        assertEquals("upstreamDenied", assertThrows(ConnectorException.class, () -> read(r, "table", Map.of("query", "up"))).code());
        status = 503;
        assertEquals("unavailable", assertThrows(ConnectorException.class, () -> read(r, "table", Map.of("query", "up"))).code());
    }

    @Test
    void theLoginIsTheTargetsTheConnectorOnlySendsThroughIt() {
        scope = Optional::empty;
        String basic = "Basic " + Base64.getEncoder().encodeToString("capisco:s3cret-fixture".getBytes(StandardCharsets.UTF_8));
        read(registry(connector(200, 1500, 0), basic), "table", Map.of("query", "up"));
        assertEquals(basic, auth.getFirst());
        read(registry(connector(200, 1500, 0), null), "table", Map.of("query", "up"));
        assertEquals("null", auth.getLast(), "no login configured: none sent");
    }

    @Test
    void threeFixedReadOperationsWithThePinnedQuery() {
        scope = Optional::empty;
        var c = connector(200, 1500, 0);
        assertEquals(List.of("instant", "table", "range"), c.fixedOperations().stream().map(f -> f.id()).toList());
        assertTrue(c.fixedOperations().stream().allMatch(f -> f.kind() == OperationKind.READ));
        var r = registry(c, null);
        assertEquals(Set.of("instant", "range", "table"), r.ops.keySet());
        var range = r.ops.get("range");
        assertEquals(Set.of("query"), range.pinnedParams());
        var rangeParam = range.params().stream().filter(p -> p.name().equals("range")).findFirst().orElseThrow();
        assertEquals(List.of("15m", "1h", "6h", "24h", "7d", "30d"), rangeParam.options());
        scope = () -> { throw new IllegalStateException("no tenant assigned"); };
        var e = assertThrows(ConnectorException.class, () -> r.read("range", Map.of("query", "x"), 10));
        assertEquals("noTenant", e.code());
        assertEquals(403, e.status());
    }

    @Test
    void hostReadForTheAlertPollerIgnoresTheCallersScope() {
        scope = () -> { throw new IllegalStateException("no session on a timer thread"); };
        var r = registry(connector(200, 1500, 0), null);
        var rows = r.readAsHost("table", Map.of("query", "ALERTS{alertstate=\"firing\"}")).rows();
        assertEquals(2, rows.size());
        assertNull(queries.getFirst().get("extra_filters[]"));
        assertEquals("ALERTS{alertstate=\"firing\"}", queries.getFirst().get("query").getFirst());
    }

    @Test
    void unknownOperationInTheTargetIsAConfigurationError() {
        scope = Optional::empty;
        var target = new StandInTarget("app-metrics", base, null, List.of(Map.of("id", "write")));
        var e = assertThrows(ConnectorException.class, () -> connector(200, 1500, 0).operations(target));
        assertEquals("misconfigured", e.code());
        var twice = new StandInTarget("app-metrics", base, null, List.of(Map.of("id", "table"), Map.of("id", "table")));
        assertThrows(ConnectorException.class, () -> connector(200, 1500, 0).operations(twice));
        var some = new StandInTarget("app-metrics", base, null, List.of(Map.of("id", "range")));
        assertEquals(List.of("range"), connector(200, 1500, 0).operations(some).stream().map(ConnectorOperation::id).toList());
    }

    // ---------------------------------------------------------------- the module entry point

    /** The host as a module sees it: a scope, a directory and settings below app.connectors. */
    static ConnectorHost host(Optional<Set<String>> visible, Map<String, String> settings, Map<String, List<String>> lists) {
        ModuleTenantScope scope = new ModuleTenantScope() {
            @Override public Optional<Set<String>> visibleTenantKeys(ModuleTenantKeyKind kind) {
                assertEquals(ModuleTenantKeyKind.PLATFORM_ID, kind, "the store's tenant label carries the data id");
                return visible;
            }
            @Override public boolean unrestricted() { return visible.isEmpty(); }
        };
        return new ConnectorHost() {
            @Override public ModuleTenantScope tenantScope() { return scope; }
            @Override public ai.octryx.capisco.moduleapi.TenantDirectory tenants() {
                return () -> List.of(new TenantInfo(1L, "Tenant B", null, Map.of(), "tenant-b"));
            }
            @Override public Optional<String> setting(String name) { return Optional.ofNullable(settings.get(name)); }
            @Override public Optional<List<String>> settingList(String name) { return Optional.ofNullable(lists.get(name)); }
        };
    }

    @Test
    void theProviderIsFoundThroughServiceLoaderAndReadsItsSettings() {
        var providers = ServiceLoader.load(ConnectorProvider.class).stream().map(ServiceLoader.Provider::get).toList();
        assertEquals(1, providers.size());
        assertInstanceOf(PrometheusConnectorProvider.class, providers.getFirst());
        var host = host(Optional.of(Set.of("tenant-b")), Map.of("prometheus.max-series", "1"), Map.of("prometheus.tenant-metrics", List.of("http_*")));
        var connectors = providers.getFirst().connectors(host);
        assertEquals(List.of("prometheus"), connectors.stream().map(c -> c.id()).toList());
        var r = new Bound((PrometheusConnector) connectors.getFirst(), new StandInTarget(base));
        var e = assertThrows(ConnectorException.class, () -> r.read("table", Map.of("query", "http_requests_total"), 100));
        assertEquals("tooManySeries", e.code(), "max-series = 1 from the settings");
        assertEquals("http_requests_total{tenant=\"tenant-b\"}", queries.getLast().get("query").getFirst(), "the host's tenant scope");
        assertEquals("metricNotAllowed", assertThrows(ConnectorException.class,
                () -> r.read("table", Map.of("query", "up"), 100)).code(), "tenant-metrics from the settings");
    }

    @Test
    void tenantNamesComeFromTheHostsDirectory() {
        var host = host(Optional.empty(), Map.of(), Map.of());
        var r = new Bound(new PrometheusConnector(host), new StandInTarget(base));
        var rows = r.read("table", Map.of("query", "http_requests_total"), 100).rows();
        assertEquals("Tenant B", rows.stream().filter(x -> "tenant-b".equals(x.get("tenant"))).findFirst().orElseThrow().get("tenantName"));
        assertEquals("tenant-a", rows.stream().filter(x -> "tenant-a".equals(x.get("tenant"))).findFirst().orElseThrow().get("tenantName"),
                "a key the directory does not know is shown as the key");
    }

    @Test
    void aSettingThatIsNoNumberStopsOnlyThisModule() {
        var host = host(Optional.empty(), Map.of("prometheus.max-series", "many"), Map.of());
        assertThrows(IllegalStateException.class, () -> new PrometheusConnectorProvider().connectors(host));
    }
}
