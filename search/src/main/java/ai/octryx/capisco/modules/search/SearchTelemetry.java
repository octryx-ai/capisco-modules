package ai.octryx.capisco.modules.search;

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
 * The logs of one search target in the shapes of the log widgets. Each request is a bool query: the time range and the
 * caller's tenants as filters, the widget's filters as terms, the search text as a phrase on the message.
 */
final class SearchTelemetry implements TelemetryReader {

    private final SearchConnector c;
    private final SearchFields f;
    private final ConnectorTarget target;

    SearchTelemetry(SearchConnector connector, ConnectorTarget target) {
        this.c = connector;
        this.f = connector.fields();
        this.target = target;
    }

    @Override
    public Set<TelemetryShape> shapes() {
        return Set.of(TelemetryShape.LOGS);
    }

    @Override
    public Page<LogLine> logs(TelemetryQuery q) {
        Set<String> visible = c.visible();
        Instant from = q.since() != null && q.since().isAfter(q.from()) ? q.since() : q.from();
        var body = body(q, from, q.to(), visible, null);
        body.put("size", q.limit() + 1);
        body.put("sort", List.of(Map.of(f.time(), Map.of("order", "desc"))));
        return Page.of(lines(c.search(target, body), visible), q.limit());
    }

    @Override
    public List<FacetValue> logFacets(TelemetryQuery q, List<String> fields, int perField) {
        if (fields.size() > 12) throw ConnectorException.invalidParams("At most 12 facets.");
        Set<String> visible = c.visible();
        var aggs = new LinkedHashMap<String, Object>();
        for (int i = 0; i < fields.size(); i++) {
            aggs.put("f" + i, Map.of("terms", Map.of("field", f.of(fields.get(i)), "size", Math.max(1, Math.min(perField, 50)))));
        }
        var body = body(q, q.from(), q.to(), visible, null);
        body.put("size", 0);
        body.put("aggs", aggs);
        Json result = c.search(target, body).path("aggregations");
        var out = new ArrayList<FacetValue>();
        for (int i = 0; i < fields.size(); i++) {
            for (Json b : result.path("f" + i).path("buckets")) {
                out.add(new FacetValue(fields.get(i), b.path("key").asText(""), (long) number(b.path("doc_count"))));
            }
        }
        return out;
    }

    @Override
    public List<Bucket> logHistogram(TelemetryQuery q, Duration step) {
        long seconds = Math.max(1, step.toSeconds());
        if (Duration.between(q.from(), q.to()).toSeconds() / seconds > 2000) throw ConnectorException.invalidParams("Too many buckets: choose a longer step.");
        Set<String> visible = c.visible();
        var body = body(q, q.from(), q.to(), visible, null);
        body.put("size", 0);
        body.put("aggs", Map.of("t", Map.of("date_histogram", Map.of("field", f.time(), "fixed_interval", seconds + "s", "min_doc_count", 1),
                "aggs", Map.of("s", Map.of("terms", Map.of("field", f.severity(), "size", 20, "missing", ""))))));
        var out = new ArrayList<Bucket>();
        for (Json t : c.search(target, body).path("aggregations").path("t").path("buckets")) {
            Instant start = Instant.ofEpochMilli((long) number(t.path("key")));
            for (Json s : t.path("s").path("buckets")) out.add(new Bucket(start, s.path("key").asText(""), (long) number(s.path("doc_count"))));
        }
        return out;
    }

    @Override
    public List<LogLine> logContext(String service, Instant at, int before, int after) {
        Set<String> visible = c.visible();
        var none = new TelemetryQuery(at.minus(Duration.ofHours(1)), at.plus(Duration.ofHours(1)), null, Map.of(), Map.of(), null, null, null, 1);
        int b = Math.max(0, Math.min(before, 200)), a = Math.max(0, Math.min(after, 200));
        var earlier = new ArrayList<LogLine>();
        if (b > 0) {
            var body = body(none, at.minus(Duration.ofHours(1)), at.plusMillis(1), visible, service);
            body.put("size", b);
            body.put("sort", List.of(Map.of(f.time(), Map.of("order", "desc"))));
            earlier.addAll(lines(c.search(target, body), visible));
        }
        if (a > 0) {
            var body = body(none, at.plusMillis(1), at.plus(Duration.ofHours(1)), visible, service);
            body.put("size", a);
            body.put("sort", List.of(Map.of(f.time(), Map.of("order", "asc"))));
            earlier.addAll(lines(c.search(target, body), visible));
        }
        earlier.sort(Comparator.comparing(LogLine::time));
        return earlier;
    }

    /** The bool query of a read: time and tenants as filters, then the widget's filters and text. */
    private Map<String, Object> body(TelemetryQuery q, Instant from, Instant to, Set<String> visible, String service) {
        var filter = new ArrayList<Object>();
        filter.add(Map.of("range", Map.of(f.time(), Map.of("gte", from.toString(), "lt", to.toString()))));
        if (visible != null) filter.add(Map.of("terms", Map.of(f.tenant(), List.copyOf(visible))));
        if (service != null && !service.isBlank()) filter.add(Map.of("term", Map.of(f.service(), service)));
        q.include().forEach((field, values) -> filter.add(Map.of("terms", Map.of(f.of(field), values))));
        if (q.traceId() != null && !q.traceId().isBlank()) filter.add(Map.of("term", Map.of(f.traceId(), q.traceId())));
        var mustNot = new ArrayList<Object>();
        q.exclude().forEach((field, values) -> mustNot.add(Map.of("terms", Map.of(f.of(field), values))));
        var bool = new LinkedHashMap<String, Object>();
        bool.put("filter", filter);
        if (!mustNot.isEmpty()) bool.put("must_not", mustNot);
        if (q.text() != null && !q.text().isBlank()) bool.put("must", List.of(Map.of("match_phrase", Map.of(f.body(), q.text().strip()))));
        var body = new LinkedHashMap<String, Object>();
        body.put("query", Map.of("bool", bool));
        body.put("track_total_hits", false);
        return body;
    }

    /** The hits as log lines; a hit whose tenant is not visible is left out (the filter should already exclude it). */
    private List<LogLine> lines(Json answer, Set<String> visible) {
        var out = new ArrayList<LogLine>();
        for (Json hit : answer.path("hits").path("hits")) {
            Json src = hit.path("_source");
            if (visible != null && !visible.contains(value(src, f.tenant()))) continue;
            Map<String, String> attrs = new TreeMap<>(), resource = new TreeMap<>();
            String host = value(src, f.host());
            if (!host.isEmpty()) resource.put("host.name", host);
            Map<String, String> all = new TreeMap<>();
            flatten(src, "", all);
            for (String known : List.of(f.time(), f.body(), f.severity(), f.service(), f.host(), f.traceId(), f.spanId(), f.tenant())) all.remove(known);
            // attributes under the configured prefix keep their own name, so attr.<key> finds them again
            all.forEach((k, v) -> attrs.put(!f.attributePrefix().isEmpty() && k.startsWith(f.attributePrefix())
                    ? k.substring(f.attributePrefix().length()) : k, v));
            out.add(new LogLine(time(value(src, f.time())), value(src, f.severity()), value(src, f.service()), value(src, f.body()),
                    value(src, f.traceId()), value(src, f.spanId()), attrs, resource));
        }
        return out;
    }

    /** A field by its dotted name: a flat key first, then nested objects. */
    static String value(Json src, String dotted) {
        Json flat = src.path(dotted);
        if (!flat.isMissing()) return flat.asText("");
        Json at = src;
        for (String part : dotted.split("\\.")) at = at.path(part);
        return at.isMissing() ? "" : at.asText("");
    }

    private static void flatten(Json node, String prefix, Map<String, String> out) {
        for (String key : node.keys()) {
            Json v = node.path(key);
            String name = prefix.isEmpty() ? key : prefix + "." + key;
            if (!v.keys().isEmpty()) flatten(v, name, out);
            else if (!v.isArray() && out.size() < 100) out.put(name, v.asText(""));
        }
    }

    private static Instant time(String text) {
        try {
            return Instant.parse(text);
        } catch (RuntimeException e) {
            try {
                return Instant.ofEpochMilli(Long.parseLong(text));
            } catch (NumberFormatException n) {
                return Instant.EPOCH;
            }
        }
    }

    private static double number(Json v) {
        try {
            return Double.parseDouble(v.asText("0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
