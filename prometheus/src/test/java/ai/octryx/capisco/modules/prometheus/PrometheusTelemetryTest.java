package ai.octryx.capisco.modules.prometheus;

import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.telemetry.Telemetry.MetricPoint;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryQuery;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryShape;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The metric reader of a Prometheus target: the tenant matcher in every query, only allowed metrics for tenant callers,
 * series per service with grouping labels, filters only on allowed labels, and nothing sent for a refused call.
 */
class PrometheusTelemetryTest extends StandInStore {

    private static final Instant TO = NOW, FROM = NOW.minus(Duration.ofHours(1));

    private TelemetryQuery window(Map<String, List<String>> include, Map<String, List<String>> exclude) {
        return new TelemetryQuery(FROM, TO, null, include, exclude, null, null, null, 1000);
    }

    private PrometheusTelemetry reader() {
        return new PrometheusTelemetry(connector(200, 1500, 0), new StandInTarget(base));
    }

    private static String serviceMatrix() {
        return "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":["
                + "{\"metric\":{\"service\":\"payment\",\"status\":\"500\"},\"values\":[[1793786400,\"0.5\"],[1793786460,\"NaN\"]]},"
                + "{\"metric\":{\"service\":\"checkout\",\"status\":\"200\"},\"values\":[[1793786400,\"12.25\"]]}]}}";
    }

    @Test
    void aTenantCallersSeriesCarryTheTenantMatcherAndComePerService() {
        scope = () -> Optional.of(Set.of("tenant-b"));
        answer = serviceMatrix();
        List<MetricPoint> points = reader().metric(window(Map.of("service", List.of("payment", "checkout")), Map.of("status", List.of("404"))),
                "http_requests_total", "rate", Duration.ofMinutes(1), List.of("attr.status"));
        String query = queries.get(0).get("query").get(0);
        assertEquals("/api/v1/query_range", paths.get(0));
        assertTrue(query.startsWith("sum by (service, status) (rate(http_requests_total{"), query);
        assertTrue(query.contains("tenant=\"tenant-b\""), query);
        assertTrue(query.contains("service=~\"^(payment|checkout)$\"") && query.contains("status!=\"404\""), query);
        assertEquals("60s", queries.get(0).get("step").get(0));
        assertEquals(List.of("{tenant=\"tenant-b\"}"), queries.get(0).get("extra_filters[]"));
        assertEquals(2, points.size(), "NaN is left out");
        assertEquals(Set.of("payment", "checkout"), new HashSet<>(points.stream().map(MetricPoint::service).toList()));
        assertEquals("500", points.stream().filter(p -> p.service().equals("payment")).findFirst().orElseThrow().attributes().get("attr.status"));
    }

    @Test
    void aTenantCallerNamingAMetricOffTheListGetsNothingAndNothingIsSent() {
        scope = () -> Optional.of(Set.of("tenant-b"));
        var e = assertThrows(ConnectorException.class, () -> reader().metric(window(Map.of(), Map.of()), "node_cpu_seconds_total",
                "avg", Duration.ofMinutes(1), List.of()));
        assertEquals("metricNotAllowed", e.code());
        assertTrue(queries.isEmpty());
    }

    @Test
    void withoutATenantNothingIsReadAndFiltersStayOnAllowedLabels() {
        scope = () -> { throw new IllegalStateException("no session"); };
        assertThrows(ConnectorException.class, () -> reader().metricNames(window(Map.of(), Map.of())));
        scope = Optional::empty;
        assertThrows(ConnectorException.class, () -> reader().metric(window(Map.of("tenant", List.of("tenant-a")), Map.of()),
                "up", "avg", Duration.ofMinutes(1), List.of()), "the tenant label is never a filter");
        assertThrows(ConnectorException.class, () -> reader().metric(window(Map.of("attr.email", List.of("x")), Map.of()),
                "up", "avg", Duration.ofMinutes(1), List.of()), "a label that may not leave is no filter either");
        assertThrows(ConnectorException.class, () -> reader().metric(window(Map.of(), Map.of()), "up} or vector(1",
                "avg", Duration.ofMinutes(1), List.of()));
        assertTrue(queries.isEmpty());
    }

    @Test
    void metricNamesOfATenantCallerAreTheAllowedOnesOfItsSeries() {
        scope = () -> Optional.of(Set.of("tenant-a", "tenant-b"));
        answer = "{\"status\":\"success\",\"data\":[\"app_orders_total\",\"node_load1\",\"up\",\"bad name\"]}";
        var reader = reader();
        assertEquals(Set.of(TelemetryShape.METRICS), reader.shapes());
        assertEquals(List.of("app_orders_total", "up"), reader.metricNames(window(Map.of(), Map.of())));
        assertEquals("/api/v1/label/__name__/values", paths.get(0));
        assertEquals("{tenant=~\"^(tenant-a|tenant-b)$\"}", queries.get(0).get("match[]").get(0));
    }

    @Test
    void anUnrestrictedCallerReadsAverageSeriesWithoutAMatcher() {
        scope = Optional::empty;
        answer = serviceMatrix();
        reader().metric(window(Map.of(), Map.of()), "process_cpu_seconds", "avg", Duration.ofMinutes(5), List.of());
        assertEquals("avg by (service) (process_cpu_seconds{})", queries.get(0).get("query").get(0));
        assertNull(queries.get(0).get("extra_filters[]"));
    }
}
