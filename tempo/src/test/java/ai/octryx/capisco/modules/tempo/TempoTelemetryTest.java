package ai.octryx.capisco.modules.tempo;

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
 * The trace reader of a Tempo target: the tenant condition in every TraceQL search, errors from a second search, a
 * fetched trace shown only when all its spans are the caller's, OTLP ids and attributes mapped, refusals before sending.
 */
class TempoTelemetryTest extends StandInTempo {

    private static final Instant TO = Instant.parse("2026-12-08T10:00:00Z"), FROM = TO.minus(Duration.ofHours(1));
    private Supplier<Optional<Set<String>>> scope = () -> Optional.of(Set.of("fernhill-eu"));

    private TempoTelemetry reader(TempoTenants.Mode mode, List<String> orgs) {
        return new TempoTelemetry(new TempoConnector(new TempoTenants(mode, "tenant.id", orgs, () -> scope.get())), target());
    }

    private static TelemetryQuery q(String text, Map<String, List<String>> include, Long minMs) {
        return new TelemetryQuery(FROM, TO, text, include, Map.of(), null, null, minMs, 50);
    }

    private static final String FOUND = "{\"traces\":[{\"traceID\":\"4bf92f3577b34da6a3ce929d0e0e4736\",\"rootServiceName\":\"web-frontend\","
            + "\"rootTraceName\":\"POST /checkout\",\"startTimeUnixNano\":\"1796724000000000000\",\"durationMs\":5024,"
            + "\"spanSets\":[{\"matched\":5}]},{\"traceID\":\"00f067aa0ba902b7\",\"rootServiceName\":\"web-frontend\","
            + "\"rootTraceName\":\"GET /books/{id}\",\"startTimeUnixNano\":\"1796724010000000000\",\"durationMs\":18}]}";

    @Test
    void theTraceListSearchesWithTheTenantAndMarksTracesWithErrors() {
        answer = FOUND;
        answers.put("errors", "{\"traces\":[{\"traceID\":\"4bf92f3577b34da6a3ce929d0e0e4736\"}]}");
        var page = reader(TempoTenants.Mode.ATTRIBUTE, List.of()).traces(q("checkout", Map.of("service", List.of("web-frontend"),
                "kind", List.of("Server")), 500L));
        String search = queries.get(0).get("q");
        assertEquals("/api/search", paths.get(0));
        assertTrue(search.startsWith("{ resource.tenant.id = \"fernhill-eu\" && "), search);
        assertTrue(search.contains("trace:rootService = \"web-frontend\"") && search.contains("(kind = server)"), search);
        assertTrue(search.contains("trace:rootName =~ \"(?i).*checkout.*\"") && search.contains("trace:duration >= 500ms"), search);
        assertTrue(queries.get(1).get("q").endsWith("&& status = error }"));
        assertEquals(2, page.rows().size());
        TraceSummary first = page.rows().get(1);
        assertEquals(List.of("4bf92f3577b34da6a3ce929d0e0e4736", "POST /checkout", 5, 1),
                List.of(first.traceId(), first.rootName(), first.spans(), first.errors()));
        assertEquals(0, page.rows().get(0).errors());
    }

    private static String trace(String tenantOfSecond) {
        return "{\"trace\":{\"resourceSpans\":["
                + "{\"resource\":{\"attributes\":[{\"key\":\"service.name\",\"value\":{\"stringValue\":\"web-frontend\"}},"
                + "{\"key\":\"tenant.id\",\"value\":{\"stringValue\":\"fernhill-eu\"}}]},\"scopeSpans\":[{\"spans\":[{"
                + "\"traceId\":\"S/kvNXezTaajzpKdDg5HNg==\",\"spanId\":\"APBnqgupArc=\",\"name\":\"POST /checkout\",\"kind\":\"SPAN_KIND_SERVER\","
                + "\"startTimeUnixNano\":\"1796724000000000000\",\"endTimeUnixNano\":\"1796724005024000000\","
                + "\"status\":{\"code\":\"STATUS_CODE_ERROR\",\"message\":\"bad gateway\"},"
                + "\"attributes\":[{\"key\":\"http.route\",\"value\":{\"stringValue\":\"/checkout\"}},{\"key\":\"http.status\",\"value\":{\"intValue\":\"502\"}}]}]}]},"
                + "{\"resource\":{\"attributes\":[{\"key\":\"service.name\",\"value\":{\"stringValue\":\"payment\"}},"
                + "{\"key\":\"tenant.id\",\"value\":{\"stringValue\":\"" + tenantOfSecond + "\"}}]},\"scopeSpans\":[{\"spans\":[{"
                + "\"traceId\":\"S/kvNXezTaajzpKdDg5HNg==\",\"spanId\":\"AAAAAAAAAAE=\",\"parentSpanId\":\"APBnqgupArc=\",\"name\":\"Authorise\","
                + "\"startTimeUnixNano\":\"1796724000010000000\",\"endTimeUnixNano\":\"1796724005010000000\"}]}]}]}}";
    }

    @Test
    void aTraceIsShownOnlyWhenAllItsSpansAreTheCallersOwn() {
        answer = trace("fernhill-eu");
        var spans = reader(TempoTenants.Mode.ATTRIBUTE, List.of()).trace("4BF92F3577B34DA6A3CE929D0E0E4736", FROM, TO);
        assertEquals("/api/v2/traces/4bf92f3577b34da6a3ce929d0e0e4736", paths.get(0));
        assertEquals(2, spans.size());
        Span root = spans.get(0), child = spans.get(1);
        assertEquals(List.of("4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7", "Error", "Server", "502"),
                List.of(root.traceId(), root.spanId(), root.status(), root.kind(), root.attributes().get("http.status")));
        assertEquals(5024.0, root.durationMs(), 0.001);
        assertEquals("00f067aa0ba902b7", child.parentSpanId());
        answer = trace("fernhill-uk");
        assertTrue(reader(TempoTenants.Mode.ATTRIBUTE, List.of()).trace("4bf92f3577b34da6a3ce929d0e0e4736", FROM, TO).isEmpty());
        answer = "404";
        assertTrue(reader(TempoTenants.Mode.ATTRIBUTE, List.of()).trace("4bf92f3577b34da6a3ce929d0e0e4736", FROM, TO).isEmpty());
    }

    @Test
    void idsComeBackWithTheirLeadingZerosWhateverTheEncoding() {
        assertEquals("000785dc603eda8e85a4048a56af39de", OtlpTrace.hex("785dc603eda8e85a4048a56af39de"));
        assertEquals("00f067aa0ba902b7", OtlpTrace.hex("f067aa0ba902b7"));
        assertEquals("f549ac95128711ec9e20a907ef4261b2", OtlpTrace.hex("9UmslRKHEeyeIKkH70Jhsg=="));
        assertEquals("", OtlpTrace.hex("not an id!"));
    }

    @Test
    void orgIdModeSendsOrgIdsAndNoCondition() {
        answer = FOUND;
        scope = () -> Optional.of(Set.of("fernhill-eu", "fernhill-uk"));
        reader(TempoTenants.Mode.ORG_ID, List.of()).traces(q(null, Map.of(), null));
        assertEquals("fernhill-eu|fernhill-uk", orgIds.get(0));
        assertEquals("{}", queries.get(0).get("q"));
        scope = Optional::empty;
        assertThrows(ConnectorException.class, () -> reader(TempoTenants.Mode.ORG_ID, List.of()).traces(q(null, Map.of(), null)));
    }

    @Test
    void refusedBeforeAnythingIsSent() {
        var r = reader(TempoTenants.Mode.ATTRIBUTE, List.of());
        assertThrows(ConnectorException.class, () -> r.trace("x\" || true", FROM, TO));
        assertThrows(ConnectorException.class, () -> r.traces(q(null, Map.of("attr.a\" || x", List.of("1")), null)));
        assertThrows(ConnectorException.class, () -> r.traces(q(null, Map.of("status", List.of("broken")), null)));
        scope = () -> { throw new IllegalStateException("no session"); };
        assertThrows(ConnectorException.class, () -> r.traces(q(null, Map.of(), null)));
        assertTrue(paths.isEmpty());
    }

    @Test
    void theServicesOperationAsksForTheCallersServices() {
        answer = "{\"tagValues\":[{\"type\":\"string\",\"value\":\"payment\"}]}";
        var op = new TempoConnector(new TempoTenants(TempoTenants.Mode.ATTRIBUTE, "tenant.id", List.of(), () -> scope.get())).operations(target()).get(0);
        var rows = op.read(new ConnectorCall(target(), Map.of(), 10)).rows();
        assertEquals("{ resource.tenant.id = \"fernhill-eu\" }", queries.get(0).get("q"));
        assertEquals(List.of(Map.of("service", "payment")), rows);
    }
}
