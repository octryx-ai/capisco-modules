package ai.octryx.capisco.modules.search;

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
 * The log reader of an Elasticsearch / OpenSearch target: a tenant terms filter in every search, filters as terms,
 * text as a phrase, documents (flat or nested) as lines, aggregations as facets and volume, refusals before sending.
 */
class SearchTelemetryTest extends StandInSearch {

    private static final Instant TO = Instant.parse("2026-12-08T10:00:00Z"), FROM = TO.minus(Duration.ofHours(1));
    private Supplier<Optional<Set<String>>> scope = () -> Optional.of(Set.of("fernhill-eu"));

    private SearchConnector connector() {
        return new SearchConnector(SearchFields.ecs("logs-shop-*"), () -> scope.get());
    }

    private SearchTelemetry reader() {
        return new SearchTelemetry(connector(), target());
    }

    private static TelemetryQuery q(String text, Map<String, List<String>> include, Map<String, List<String>> exclude) {
        return new TelemetryQuery(FROM, TO, text, include, exclude, null, null, null, 50);
    }

    @Test
    void linesComeFromATenantFilteredSearch() {
        answer = "{\"hits\":{\"hits\":[{\"_source\":{\"@timestamp\":\"2026-12-08T09:59:00Z\",\"message\":\"Payment timed out\","
                + "\"log\":{\"level\":\"ERROR\"},\"service\":{\"name\":\"payment\"},\"host\":{\"name\":\"payment-1\"},\"trace.id\":\"abc\","
                + "\"tenant\":{\"id\":\"fernhill-eu\"},\"labels\":{\"order_id\":\"ORD-1\"}}},"
                + "{\"_source\":{\"@timestamp\":\"2026-12-08T09:58:00Z\",\"message\":\"x\",\"tenant\":{\"id\":\"fernhill-uk\"}}}]}}";
        var page = reader().logs(q("timed \"out\"", Map.of("service", List.of("payment"), "attr.order_id", List.of("ORD-1")),
                Map.of("severity", List.of("DEBUG"))));
        assertEquals("POST", methods.get(0));
        assertEquals("/logs-shop-*/_search", paths.get(0));
        String body = bodies.get(0);
        assertTrue(body.contains("{\"terms\":{\"tenant.id\":[\"fernhill-eu\"]}}"), body);
        assertTrue(body.contains("{\"terms\":{\"service.name\":[\"payment\"]}}") && body.contains("{\"terms\":{\"labels.order_id\":[\"ORD-1\"]}}"), body);
        assertTrue(body.contains("\"must_not\":[{\"terms\":{\"log.level\":[\"DEBUG\"]}}]"), body);
        assertTrue(body.contains("{\"match_phrase\":{\"message\":\"timed \\\"out\\\"\"}}"), body);
        assertEquals(1, page.rows().size(), "the other tenant's hit is dropped");
        LogLine line = page.rows().get(0);
        assertEquals(List.of("ERROR", "payment", "abc", "payment-1", "ORD-1"),
                List.of(line.severity(), line.service(), line.traceId(), line.resource().get("host.name"), line.attributes().get("labels.order_id")));
    }

    @Test
    void facetsAndVolumeAreAggregations() {
        answer = "{\"aggregations\":{\"f0\":{\"buckets\":[{\"key\":\"payment\",\"doc_count\":7}]}}}";
        assertEquals(List.of(new FacetValue("service", "payment", 7)), reader().logFacets(q(null, Map.of(), Map.of()), List.of("service"), 5));
        assertTrue(bodies.get(0).contains("\"aggs\":{\"f0\":{\"terms\":{\"field\":\"service.name\",\"size\":5}}}"), bodies.get(0));
        answer = "{\"aggregations\":{\"t\":{\"buckets\":[{\"key\":1796724000000,\"s\":{\"buckets\":[{\"key\":\"ERROR\",\"doc_count\":3}]}}]}}}";
        assertEquals(List.of(new Bucket(Instant.ofEpochMilli(1796724000000L), "ERROR", 3)),
                reader().logHistogram(q(null, Map.of(), Map.of()), Duration.ofMinutes(1)));
        assertTrue(bodies.get(1).contains("\"fixed_interval\":\"60s\""), bodies.get(1));
    }

    @Test
    void refusedBeforeAnythingIsSent() {
        var r = reader();
        assertThrows(ConnectorException.class, () -> r.logs(q(null, Map.of("tenant.id", List.of("fernhill-uk")), Map.of())),
                "the tenant field is never a filter");
        assertThrows(ConnectorException.class, () -> r.logs(q(null, Map.of("attr.a\"b", List.of("1")), Map.of())));
        scope = () -> { throw new IllegalStateException("no session"); };
        assertThrows(ConnectorException.class, () -> r.logs(q(null, Map.of(), Map.of())));
        scope = () -> Optional.of(Set.of("fernhill-eu"));
        assertThrows(ConnectorException.class, () -> connector().operations(target()).get(0).read(new ConnectorCall(target(), Map.of(), 10)),
                "a tenant reader gets no index list");
        assertTrue(paths.isEmpty());
        assertThrows(IllegalStateException.class, () -> SearchFields.ecs("../_cluster"));
    }

    @Test
    void anUnrestrictedReaderHasNoTenantFilterAndSeesTheIndices() {
        scope = Optional::empty;
        reader().logs(q(null, Map.of(), Map.of()));
        assertFalse(bodies.get(0).contains("tenant.id"), bodies.get(0));
        answer = "[{\"index\":\"logs-shop-2026.12.08\",\"docs.count\":\"1200\"}]";
        var rows = connector().operations(target()).get(0).read(new ConnectorCall(target(), Map.of(), 10)).rows();
        assertEquals(List.of(Map.of("index", "logs-shop-2026.12.08", "docs", 1200L)), rows);
    }
}
