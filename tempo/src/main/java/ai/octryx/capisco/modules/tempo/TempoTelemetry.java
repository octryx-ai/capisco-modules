package ai.octryx.capisco.modules.tempo;

import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.connector.ConnectorTarget;
import ai.octryx.capisco.moduleapi.telemetry.Telemetry.*;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryQuery;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryReader;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryShape;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/**
 * The traces of one Tempo target in the shapes of the trace widgets: the trace list (TraceQL search) and one trace's
 * spans. Every search carries the caller's tenant; a fetched trace is shown only when all its spans are the caller's.
 */
final class TempoTelemetry implements TelemetryReader {

    private static final Pattern TRACE_ID = Pattern.compile("[0-9a-fA-F]{16,32}");

    private final TempoConnector c;
    private final ConnectorTarget target;

    TempoTelemetry(TempoConnector connector, ConnectorTarget target) {
        this.c = connector;
        this.target = target;
    }

    @Override
    public Set<TelemetryShape> shapes() {
        return Set.of(TelemetryShape.SPANS);
    }

    @Override
    public Page<TraceSummary> traces(TelemetryQuery q) {
        Set<String> visible = c.tenants().visible();
        String condition = c.tenants().condition(visible);
        Json found = search(TraceQl.search(condition, q, false), q, q.limit() + 1, visible);
        // the search does not count errors: a second search names the traces that have an error span
        Set<String> failing = new HashSet<>();
        for (Json t : search(TraceQl.search(condition, q, true), q, q.limit() + 1, visible).path("traces")) {
            failing.add(OtlpTrace.hex(t.path("traceID").asText("")));
        }
        var out = new ArrayList<TraceSummary>();
        for (Json t : found.path("traces")) {
            String id = OtlpTrace.hex(t.path("traceID").asText(""));
            if (id.isEmpty()) continue;
            long start = Long.parseLong(t.path("startTimeUnixNano").asText("0"));
            int spans = 0;
            for (Json set : t.path("spanSets")) spans = Math.max(spans, (int) number(set.path("matched")));
            out.add(new TraceSummary(id, Instant.ofEpochSecond(start / 1_000_000_000L, start % 1_000_000_000L),
                    t.path("rootServiceName").asText(""), t.path("rootTraceName").asText(""), number(t.path("durationMs")),
                    Math.max(1, spans), failing.contains(id) ? 1 : 0));
        }
        out.sort(Comparator.comparing(TraceSummary::start).reversed());
        return Page.of(out, q.limit());
    }

    @Override
    public List<Span> trace(String traceId, Instant from, Instant to) {
        if (traceId == null || !TRACE_ID.matcher(traceId).matches()) throw ConnectorException.invalidParams("Not a trace id");
        Set<String> visible = c.tenants().visible();
        Json answer = c.get(target, "/api/v2/traces/" + traceId.toLowerCase(Locale.ROOT) + "?start=" + from.getEpochSecond()
                + "&end=" + to.getEpochSecond(), c.tenants().headers(visible), true);
        if (answer == null) return List.of();
        var read = OtlpTrace.spans(answer, c.tenants().attribute());
        // all or nothing: a trace with one span of another tenant is not shown at all
        if (read.stream().anyMatch(r -> !c.tenants().allows(r.tenant(), visible))) return List.of();
        var spans = new ArrayList<Span>();
        for (var r : read) {
            if (spans.size() >= 5000) break;
            spans.add(r.span());
        }
        return spans;
    }

    private Json search(String traceQl, TelemetryQuery q, int limit, Set<String> visible) {
        String path = "/api/search?q=" + TempoConnector.enc(traceQl) + "&start=" + q.from().getEpochSecond() + "&end="
                + Math.max(q.from().getEpochSecond() + 1, q.to().getEpochSecond()) + "&limit=" + limit + "&spss=1";
        return c.get(target, path, c.tenants().headers(visible), false);
    }

    private static double number(Json v) {
        try {
            return Double.parseDouble(v.asText("0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
