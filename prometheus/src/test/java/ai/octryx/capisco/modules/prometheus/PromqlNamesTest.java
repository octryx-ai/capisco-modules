package ai.octryx.capisco.modules.prometheus;

import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The metric names a query reads, and the tenant allow-list built on them (fail-closed). */
class PromqlNamesTest {

    @Test
    void readsTheMetricNamesOfTheMonitoringQueries() {
        assertEquals(Set.of("app_requests_total"), PromqlNames.of(
                "(sum by (tenant) (increase(app_requests_total[$__interval])) / (step() / 60)) and on() (vector(step()) >= 300)"
                        + " or (sum by (tenant) (increase(app_requests_total{status=\"500\"}[5m])) / (300 / 60))"));
        assertEquals(Set.of("app_request_seconds_bucket"), PromqlNames.of(
                "1000 * histogram_quantile(0.95, sum by (le,tenant) (increase(app_request_seconds_bucket[5m])))"));
        assertEquals(Set.of("a", "b"), PromqlNames.of("sum(rate(a[5m:1m] offset 1h)) by (x) / on(tenant) group_left(job) b @ end()"));
        assertEquals(Set.of("app_jobs_total"), PromqlNames.of("label_replace(app_jobs_total, \"dst\", \"$1\", \"src\", \"(up)\") > 1e3"));
        assertEquals(Set.of(), PromqlNames.of("vector(1) + scalar(time()) * Inf"));
    }

    @Test
    void readsATemplateAsLocalNames() {
        // a step bar chart
        assertEquals(Set.of("app_step_seconds_bucket"), PromqlNames.of("WITH (x = 1000 * histogram_quantile(0.95, sum by (le, step) "
                + "(increase(app_step_seconds_bucket{tenant!=\"\"}[24h]))) >= 0, y = (x + on(step) group_left() (label_set(vector(1e-06), "
                + "\"step\", \"mapping\"))) or x) label_set(topk(1, y), \"status\", \"01\") or label_set(topk(2, y) unless topk(1, y), \"status\", \"02\")"));
        assertEquals(Set.of("a"), PromqlNames.of("with (f(m) = sum(increase(m[5m])), g = f(a)) g * 2"));
    }

    @Test
    void aTemplateCannotHideAMetric() {
        assertThrows(PromqlNames.Unreadable.class, () -> PromqlNames.of("WITH (http_requests_total = http_requests_total) http_requests_total"));
        assertThrows(PromqlNames.Unreadable.class, () -> PromqlNames.of("WITH (y = http_requests_total, http_requests_total = 1) y"));
        assertThrows(PromqlNames.Unreadable.class, () -> PromqlNames.of("sum(a) or WITH (x = b) x"));
        assertThrows(PromqlNames.Unreadable.class, () -> PromqlNames.of("WITH (x) x"));
    }

    @Test
    void refusesWhatCannotBeChecked() {
        assertThrows(PromqlNames.Unreadable.class, () -> PromqlNames.of("{tenant=\"tenant-c\"}"));
        assertThrows(PromqlNames.Unreadable.class, () -> PromqlNames.of("sum({__name__=~\"app_.*\"})"));
        assertThrows(PromqlNames.Unreadable.class, () -> PromqlNames.of("app_requests_total{__name__=\"up\"}"));
        assertThrows(PromqlNames.Unreadable.class, () -> PromqlNames.of("count(app_requests_total{tenant=\"tenant-c\""));
        assertThrows(PromqlNames.Unreadable.class, () -> PromqlNames.of("sum(x) or {job=\"a\"}"));
    }

    PrometheusConnector connector(Optional<Set<String>> keys, List<String> allowed) {
        return new PrometheusConnector(() -> keys, k -> null, 10, 100, 1, 0, Clock.systemUTC(), allowed);
    }

    @Test
    void tenantCallersReadNothingByDefault() {
        assertTrue(PrometheusConnector.DEFAULT_TENANT_METRICS.isEmpty());
        var tenant = connector(Optional.of(Set.of("tenant-c")), PrometheusConnector.DEFAULT_TENANT_METRICS);
        assertThrows(ConnectorException.class, () -> tenant.allowedForTenants("sum(increase(app_requests_total[5m]))"));
    }

    @Test
    void tenantCallersReadOnlyListedMetrics() {
        var tenant = connector(Optional.of(Set.of("tenant-c")), List.of("app_requests_total", "app_request_seconds_*"));
        tenant.allowedForTenants("sum(increase(app_requests_total[5m]))");
        tenant.allowedForTenants("histogram_quantile(0.5, sum by (le) (rate(app_request_seconds_bucket[5m])))");
        for (String q : List.of("http_requests_total", "ALERTS{alertstate=\"firing\"}", "sum(app_requests_total) / up", "{tenant=\"tenant-c\"}")) {
            var e = assertThrows(ConnectorException.class, () -> tenant.allowedForTenants(q), q);
            assertEquals("metricNotAllowed", e.code(), q);
        }
        var nothing = connector(Optional.of(Set.of("tenant-c")), List.of("*", " "));
        assertThrows(ConnectorException.class, () -> nothing.allowedForTenants("app_requests_total"));
    }
}
