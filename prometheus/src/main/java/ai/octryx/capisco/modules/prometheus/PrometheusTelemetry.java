package ai.octryx.capisco.modules.prometheus;

import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.connector.ConnectorTarget;
import ai.octryx.capisco.moduleapi.telemetry.Telemetry.MetricPoint;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryQuery;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryReader;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryShape;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/**
 * The metrics of one Prometheus target in the shapes of the metric widgets: metric names and series per service.
 * Every query gets the caller's tenant matcher in each selector, and a tenant caller only sees the allowed metrics.
 */
final class PrometheusTelemetry implements TelemetryReader {

    private static final Pattern METRIC = Pattern.compile("[a-zA-Z_:][a-zA-Z0-9_:]{0,199}");
    private static final int MAX_NAMES = 500;

    private final PrometheusConnector c;
    private final ConnectorTarget target;

    PrometheusTelemetry(PrometheusConnector connector, ConnectorTarget target) {
        this.c = connector;
        this.target = target;
    }

    @Override
    public Set<TelemetryShape> shapes() {
        return Set.of(TelemetryShape.METRICS);
    }

    @Override
    public List<String> metricNames(TelemetryQuery q) {
        Set<String> visible = c.callerTenants();
        String match = visible == null ? "{__name__=~\".+\"}" : "{" + PromqlTenantRewriter.matcher(c.tenantLabel(), visible) + "}";
        String path = "/api/v1/label/__name__/values?match%5B%5D=" + PrometheusConnector.enc(match)
                + "&start=" + q.from().getEpochSecond() + "&end=" + q.to().getEpochSecond();
        var names = new TreeSet<String>();
        for (Json n : c.fetch(target, path, false)) {
            String name = n.asText("");
            if (METRIC.matcher(name).matches() && (visible == null || c.allowedForTenant(name))) names.add(name);
            if (names.size() >= MAX_NAMES) break;
        }
        return List.copyOf(names);
    }

    @Override
    public List<MetricPoint> metric(TelemetryQuery q, String name, String aggregation, Duration step, List<String> groupBy) {
        if (name == null || !METRIC.matcher(name).matches()) throw ConnectorException.invalidParams("Not a metric name");
        Set<String> visible = c.callerTenants();
        if (visible != null && !c.allowedForTenant(name)) {
            throw new ConnectorException(ConnectorException.FORBIDDEN, "metricNotAllowed", "Metric " + name + " is not shown to tenants");
        }
        long seconds = Math.max(1, Duration.between(q.from(), q.to()).toSeconds());
        long stepS = Math.max(15, step.toSeconds());
        if (seconds / stepS > c.maxPoints()) stepS = StepDurations.nice(StepDurations.ceilDiv(seconds, c.maxPoints()));

        String service = c.serviceLabel();
        List<String> by = new ArrayList<>();
        if (service != null) by.add(service);
        Map<String, String> groupLabels = new LinkedHashMap<>();
        for (String g : groupBy == null ? List.<String>of() : groupBy.stream().limit(3).toList()) {
            String label = label(g);
            groupLabels.put(g, label);
            if (!by.contains(label)) by.add(label);
        }
        String selector = name + "{" + String.join(",", conditions(q)) + "}";
        String inner = switch (aggregation == null ? "avg" : aggregation) {
            case "avg", "sum", "min", "max" -> selector;
            case "rate" -> "rate(" + selector + "[" + Math.max(2 * stepS, 60) + "s])";
            default -> throw ConnectorException.invalidParams("Aggregation is avg, sum, min, max or rate.");
        };
        String agg = "rate".equals(aggregation) ? "sum" : aggregation == null ? "avg" : aggregation;
        String query = agg + (by.isEmpty() ? "" : " by (" + String.join(", ", by) + ")") + " (" + inner + ")";
        String filter = visible == null ? null : PromqlTenantRewriter.matcher(c.tenantLabel(), visible);
        if (filter != null) query = CallerTenants.restrict(query, filter);

        long start = Math.floorDiv(q.from().getEpochSecond(), stepS) * stepS;
        String path = "/api/v1/query_range?query=" + PrometheusConnector.enc(query) + "&start=" + start + "&end="
                + q.to().getEpochSecond() + "&step=" + stepS + "s&timeout=" + c.queryTimeoutS() + "s" + PrometheusConnector.extra(filter);
        Json result = c.fetch(target, path).path("result");
        if (result.size() > c.maxSeries()) throw c.tooMany(result.size());
        var out = new ArrayList<MetricPoint>();
        for (Json s : result) {
            Json metric = s.path("metric");
            String svc = service == null ? "" : metric.path(service).asText("");
            Map<String, String> attrs = new LinkedHashMap<>();
            groupLabels.forEach((key, label) -> attrs.put(key, metric.path(label).asText("")));
            for (Json v : s.path("values")) {
                Double value = v.size() == 2 ? SampleValues.number(v.get(1)) : null;
                String time = v.size() == 2 ? SampleValues.time(v.get(0)) : null;
                if (value != null && time != null) out.add(new MetricPoint(Instant.parse(time), name, svc, value, "", attrs));
            }
            if (out.size() > TelemetryQuery.MAX_ROWS * 4) throw c.tooMany(result.size());
        }
        out.sort(Comparator.comparing(MetricPoint::time));
        return out;
    }

    /** The label conditions of the query's filters; only allowed labels, never the tenant label. */
    private List<String> conditions(TelemetryQuery q) {
        var out = new ArrayList<String>();
        q.include().forEach((field, values) -> out.add(condition(field, values, true)));
        q.exclude().forEach((field, values) -> out.add(condition(field, values, false)));
        return out;
    }

    private String condition(String field, List<String> values, boolean keep) {
        String label = label(field);
        if (values.size() == 1) return label + (keep ? "=" : "!=") + PromqlTenantRewriter.quote(values.get(0));
        var regex = new StringJoiner("|", "^(", ")$");
        values.forEach(v -> regex.add(PromqlTenantRewriter.regexLiteral(v)));
        return label + (keep ? "=~" : "!~") + PromqlTenantRewriter.quote(regex.toString());
    }

    /** A widget field as a label: service, attr.&lt;label&gt;, resource.&lt;label&gt; or a plain label name. */
    private String label(String field) {
        String name = "service".equals(field) && c.serviceLabel() != null ? c.serviceLabel()
                : field.startsWith("attr.") ? field.substring(5) : field.startsWith("resource.") ? field.substring(9) : field;
        if (name.equals(c.tenantLabel()) || !c.labels().contains(name)) {
            throw new ConnectorException(ConnectorException.BAD_REQUEST, "invalidParams", "Not a label of this store: " + field);
        }
        return name;
    }
}
