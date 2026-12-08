package ai.octryx.capisco.modules.loki;

import ai.octryx.capisco.moduleapi.connector.ConnectorCall;
import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.telemetry.Telemetry.*;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryQuery;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The log reader of a Loki target: the tenant matcher (or org ids) on every request, LogQL written from the widget's
 * filters with quoted values and checked labels, the answers mapped to lines, facets, buckets and context.
 */
class LokiTelemetryTest extends StandInLoki {

    private static final Instant TO = Instant.parse("2026-12-08T10:00:00Z"), FROM = TO.minus(Duration.ofHours(1));
    private Supplier<Optional<Set<String>>> scope = () -> Optional.of(Set.of("fernhill-eu"));

    private LokiConnector connector(LokiTenants.Mode mode, List<String> adminOrgs) {
        return new LokiConnector(new LokiTenants(mode, "tenant", adminOrgs, () -> scope.get()), "service_name", "detected_level", "host",
                LokiConnector.DEFAULT_STREAM_LABELS);
    }

    private LokiTelemetry reader(LokiTenants.Mode mode) {
        return new LokiTelemetry(connector(mode, List.of()), target());
    }

    private static TelemetryQuery q(String text, Map<String, List<String>> include, Map<String, List<String>> exclude, String trace) {
        return new TelemetryQuery(FROM, TO, text, include, exclude, trace, null, null, 100);
    }

    @Test
    void linesAreReadWithTheTenantMatcherAndQuotedFilters() {
        answer = "{\"status\":\"success\",\"data\":{\"resultType\":\"streams\",\"result\":[{\"stream\":{\"tenant\":\"fernhill-eu\","
                + "\"service_name\":\"payment\",\"detected_level\":\"error\",\"host\":\"payment-1\",\"trace_id\":\"abc123ef\",\"order_id\":\"ORD-1\"},"
                + "\"values\":[[\"1796724000000000000\",\"Payment timed out\"]]},{\"stream\":{\"tenant\":\"fernhill-uk\",\"service_name\":\"web\"},"
                + "\"values\":[[\"1796724001000000000\",\"other shop\"]]}]}}";
        var page = reader(LokiTenants.Mode.LABEL).logs(q("timed out (5000", Map.of("service", List.of("payment"), "attr.order.id", List.of("ORD-\"1")),
                Map.of("severity", List.of("debug", "info")), null));
        String query = queries.get(0).get("query");
        assertEquals("/loki/api/v1/query_range", paths.get(0));
        assertTrue(query.startsWith("{tenant=\"fernhill-eu\", service_name=\"payment\", detected_level!~\"^(debug|info)$\"}"), query);
        assertTrue(query.contains("|~ \"(?i)timed out \\\\(5000\"") && query.contains("| order_id=\"ORD-\\\"1\""), query);
        assertEquals("backward", queries.get(0).get("direction"));
        assertEquals(1, page.rows().size(), "the other shop's stream is dropped");
        LogLine line = page.rows().get(0);
        assertEquals(List.of("payment", "error", "abc123ef", "payment-1", "ORD-1"),
                List.of(line.service(), line.severity(), line.traceId(), line.resource().get("host.name"), line.attributes().get("order_id")));
    }

    @Test
    void facetsAndVolumeAreMetricQueriesOverTheSameSelection() {
        answer = "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":[{\"metric\":{\"service_name\":\"payment\"},\"value\":[1796724000,\"7\"]},"
                + "{\"metric\":{\"service_name\":\"web\"},\"value\":[1796724000,\"12\"]}]}}";
        var facets = reader(LokiTenants.Mode.LABEL).logFacets(q(null, Map.of(), Map.of(), null), List.of("service"), 5);
        assertEquals(List.of(new FacetValue("service", "web", 12), new FacetValue("service", "payment", 7)), facets);
        assertEquals("topk(5, sum by (service_name) (count_over_time({tenant=\"fernhill-eu\"} [3600s])))", queries.get(0).get("query"));

        answer = "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"metric\":{\"detected_level\":\"error\"},"
                + "\"values\":[[1796724060,\"3\"]]}]}}";
        var buckets = reader(LokiTenants.Mode.LABEL).logHistogram(q(null, Map.of(), Map.of(), null), Duration.ofMinutes(1));
        assertEquals(List.of(new Bucket(Instant.ofEpochSecond(1796724000), "error", 3)), buckets);
        assertEquals("60s", queries.get(1).get("step"));
    }

    @Test
    void orgIdModeSendsTheCallersTenantsAsOrgIdsAndNoMatcher() {
        scope = () -> Optional.of(Set.of("fernhill-uk", "fernhill-eu"));
        reader(LokiTenants.Mode.ORG_ID).logs(q(null, Map.of(), Map.of(), "abc123ef"));
        assertEquals("fernhill-eu|fernhill-uk", orgIds.get(0));
        assertTrue(queries.get(0).get("query").startsWith("{service_name=~\".+\"} | trace_id=\"abc123ef\""), queries.get(0).get("query"));
        scope = Optional::empty;
        assertThrows(ConnectorException.class, () -> reader(LokiTenants.Mode.ORG_ID).logs(q(null, Map.of(), Map.of(), null)),
                "an unrestricted reader needs the configured org ids");
        new LokiTelemetry(connector(LokiTenants.Mode.ORG_ID, List.of("fernhill-uk")), target()).logs(q(null, Map.of(), Map.of(), null));
        assertEquals("fernhill-uk", orgIds.get(orgIds.size() - 1));
    }

    @Test
    void refusedBeforeAnythingIsSent() {
        var r = reader(LokiTenants.Mode.LABEL);
        assertThrows(ConnectorException.class, () -> r.logs(q(null, Map.of("tenant", List.of("fernhill-uk")), Map.of(), null)),
                "the tenant label is never a filter");
        assertThrows(ConnectorException.class, () -> r.logs(q(null, Map.of("attr.a\"} or {x", List.of("1")), Map.of(), null)));
        assertThrows(ConnectorException.class, () -> r.logs(q(null, Map.of(), Map.of(), "not a trace\"")));
        scope = () -> { throw new IllegalStateException("no session"); };
        assertThrows(ConnectorException.class, () -> r.logs(q(null, Map.of(), Map.of(), null)));
        assertTrue(paths.isEmpty());
    }

    @Test
    void contextReadsBothSidesOfTheMomentForOneService() {
        answer = "{\"status\":\"success\",\"data\":{\"resultType\":\"streams\",\"result\":[{\"stream\":{\"tenant\":\"fernhill-eu\","
                + "\"service_name\":\"payment\"},\"values\":[[\"1796724000000000000\",\"a\"]]}]}}";
        var lines = reader(LokiTenants.Mode.LABEL).logContext("payment", TO, 5, 5);
        assertEquals(2, lines.size());
        assertEquals(List.of("backward", "forward"), List.of(queries.get(0).get("direction"), queries.get(1).get("direction")));
        assertEquals("{tenant=\"fernhill-eu\", service_name=\"payment\"}", queries.get(0).get("query"));
    }

    @Test
    void theLabelsOperationListsStreamLabelsOfTheCallersTenants() {
        answer = "{\"status\":\"success\",\"data\":[\"payment\",\"web\"]}";
        var op = connector(LokiTenants.Mode.LABEL, List.of()).operations(target()).get(0);
        var rows = op.read(new ConnectorCall(target(), Map.of(), 100)).rows();
        assertEquals("/loki/api/v1/label/service_name/values", paths.get(0));
        assertEquals("{tenant=\"fernhill-eu\"}", queries.get(0).get("query"));
        assertEquals(Map.of("label", "service_name", "value", "payment"), rows.get(0));
    }
}
