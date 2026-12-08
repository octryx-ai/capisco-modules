package ai.octryx.capisco.modules.loki;

import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.connector.ConnectorTarget;
import ai.octryx.capisco.moduleapi.telemetry.Telemetry.*;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryQuery;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryReader;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryShape;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * The logs of one Loki target in the shapes of the log widgets: lines, facets, volume and the lines around a line.
 * Every query is written here, with the tenant matcher (or org ids) of the caller; streams of other tenants are dropped.
 */
final class LokiTelemetry implements TelemetryReader {

    private static final Set<String> TRACE_LABELS = Set.of("trace_id", "traceid", "traceID");
    private static final Set<String> SPAN_LABELS = Set.of("span_id", "spanid", "spanID");

    private final LokiConnector c;
    private final ConnectorTarget target;

    LokiTelemetry(LokiConnector connector, ConnectorTarget target) {
        this.c = connector;
        this.target = target;
    }

    @Override
    public Set<TelemetryShape> shapes() {
        return Set.of(TelemetryShape.LOGS);
    }

    @Override
    public Page<LogLine> logs(TelemetryQuery q) {
        Set<String> visible = c.tenants().visible();
        Instant from = q.since() != null && q.since().isAfter(q.from()) ? q.since() : q.from();
        String query = selector(q, visible) + LogQl.pipeline(q, c, c.streamFields());
        List<LogLine> lines = streams(visible, "/loki/api/v1/query_range?query=" + LokiConnector.enc(query) + "&start=" + ns(from)
                + "&end=" + ns(q.to()) + "&limit=" + (q.limit() + 1) + "&direction=backward");
        lines.sort(Comparator.comparing(LogLine::time).reversed());
        return Page.of(lines, q.limit());
    }

    @Override
    public List<FacetValue> logFacets(TelemetryQuery q, List<String> fields, int perField) {
        if (fields.size() > 12) throw ConnectorException.invalidParams("At most 12 facets.");
        Set<String> visible = c.tenants().visible();
        long seconds = Math.max(1, Duration.between(q.from(), q.to()).toSeconds());
        String logs = selector(q, visible) + LogQl.pipeline(q, c, c.streamFields());
        var out = new ArrayList<FacetValue>();
        for (String field : fields) {
            String label = LogQl.labelOf(field, c);
            String query = "topk(" + Math.max(1, Math.min(perField, 50)) + ", sum by (" + label + ") (count_over_time(" + logs + " [" + seconds + "s])))";
            Json result = c.get(target, "/loki/api/v1/query?query=" + LokiConnector.enc(query) + "&time=" + ns(q.to()),
                    c.tenants().headers(visible)).path("result");
            var values = new ArrayList<FacetValue>();
            for (Json s : result) {
                long n = Math.round(number(s.path("value").get(1)));
                values.add(new FacetValue(field, s.path("metric").path(label).asText(""), n));
            }
            values.sort(Comparator.comparingLong(FacetValue::count).reversed());
            out.addAll(values);
        }
        return out;
    }

    @Override
    public List<Bucket> logHistogram(TelemetryQuery q, Duration step) {
        long seconds = Math.max(1, step.toSeconds());
        if (Duration.between(q.from(), q.to()).toSeconds() / seconds > 2000) throw ConnectorException.invalidParams("Too many buckets: choose a longer step.");
        Set<String> visible = c.tenants().visible();
        String logs = selector(q, visible) + LogQl.pipeline(q, c, c.streamFields());
        String query = "sum by (" + c.severityLabel() + ") (count_over_time(" + logs + " [" + seconds + "s]))";
        long start = Math.floorDiv(q.from().getEpochSecond(), seconds) * seconds;
        Json result = c.get(target, "/loki/api/v1/query_range?query=" + LokiConnector.enc(query) + "&start=" + start + "&end="
                + q.to().getEpochSecond() + "&step=" + seconds + "s", c.tenants().headers(visible)).path("result");
        var out = new ArrayList<Bucket>();
        for (Json s : result) {
            String severity = s.path("metric").path(c.severityLabel()).asText("");
            for (Json v : s.path("values")) {
                // count_over_time at t counts the step before t: the bucket starts one step earlier
                long t = Math.round(number(v.get(0))) - seconds;
                out.add(new Bucket(Instant.ofEpochSecond(t), severity, Math.round(number(v.get(1)))));
            }
        }
        out.sort(Comparator.comparing(Bucket::start));
        return out;
    }

    @Override
    public List<LogLine> logContext(String service, Instant at, int before, int after) {
        Set<String> visible = c.tenants().visible();
        var parts = new ArrayList<String>();
        String matcher = c.tenants().matcher(visible);
        if (matcher != null) parts.add(matcher);
        parts.add(service == null || service.isBlank() ? c.serviceLabel() + "=~\".+\"" : c.serviceLabel() + "=" + LogQl.quote(service));
        String q = LokiConnector.enc("{" + String.join(", ", parts) + "}");
        int b = Math.max(0, Math.min(before, 200)), a = Math.max(0, Math.min(after, 200));
        Instant hour = at.minus(Duration.ofHours(1)), later = at.plus(Duration.ofHours(1));
        var earlier = b == 0 ? new ArrayList<LogLine>() : streams(visible, "/loki/api/v1/query_range?query=" + q + "&start=" + ns(hour)
                + "&end=" + (ns(at) + 1) + "&limit=" + b + "&direction=backward");
        var next = a == 0 ? new ArrayList<LogLine>() : streams(visible, "/loki/api/v1/query_range?query=" + q + "&start=" + (ns(at) + 1)
                + "&end=" + ns(later) + "&limit=" + a + "&direction=forward");
        earlier.addAll(next);
        earlier.sort(Comparator.comparing(LogLine::time));
        return earlier;
    }

    private String selector(TelemetryQuery q, Set<String> visible) {
        return LogQl.selector(c.tenants().matcher(visible), q, c, c.streamFields());
    }

    /** The lines of a streams answer, each with its stream's labels; streams of other tenants are left out. */
    private ArrayList<LogLine> streams(Set<String> visible, String path) {
        Json data = c.get(target, path, c.tenants().headers(visible));
        if (!"streams".equals(data.path("resultType").asText(""))) {
            throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "Loki did not answer log streams");
        }
        var out = new ArrayList<LogLine>();
        for (Json stream : data.path("result")) {
            Map<String, String> labels = new TreeMap<>();
            Json l = stream.path("stream");
            for (String key : l.keys()) labels.put(key, l.path(key).asText(""));
            if (!c.tenants().allows(labels, visible)) continue;
            for (Json v : stream.path("values")) out.add(line(labels, v));
        }
        return out;
    }

    private LogLine line(Map<String, String> labels, Json value) {
        Map<String, String> attrs = new TreeMap<>(), resource = new TreeMap<>();
        String trace = "", span = "";
        for (var e : labels.entrySet()) {
            String k = e.getKey();
            if (TRACE_LABELS.contains(k)) trace = e.getValue();
            else if (SPAN_LABELS.contains(k)) span = e.getValue();
            else if (k.equals(c.hostLabel())) resource.put("host.name", e.getValue());
            else if (!k.equals(c.tenantLabel()) && !k.equals(c.serviceLabel()) && !k.equals(c.severityLabel())) attrs.put(k, e.getValue());
        }
        long nanos = Long.parseLong(value.get(0).asText("0"));
        Instant time = Instant.ofEpochSecond(nanos / 1_000_000_000L, nanos % 1_000_000_000L);
        return new LogLine(time, labels.getOrDefault(c.severityLabel(), ""), labels.getOrDefault(c.serviceLabel(), ""),
                value.get(1).asText(""), trace, span, attrs, resource);
    }

    private static long ns(Instant t) {
        return t.getEpochSecond() * 1_000_000_000L + t.getNano();
    }

    private static double number(Json v) {
        try {
            return v == null ? 0 : Double.parseDouble(v.asText("0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
