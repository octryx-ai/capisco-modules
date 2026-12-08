package ai.octryx.capisco.modules.prometheus;

import ai.octryx.capisco.moduleapi.ModuleTenantKeyKind;
import ai.octryx.capisco.moduleapi.TenantInfo;
import ai.octryx.capisco.moduleapi.connector.AuthMode;
import ai.octryx.capisco.moduleapi.connector.ColumnType;
import ai.octryx.capisco.moduleapi.connector.Connector;
import ai.octryx.capisco.moduleapi.connector.ConnectorCall;
import ai.octryx.capisco.moduleapi.connector.ConnectorColumn;
import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.connector.ConnectorHost;
import ai.octryx.capisco.moduleapi.connector.ConnectorOperation;
import ai.octryx.capisco.moduleapi.connector.ConnectorParam;
import ai.octryx.capisco.moduleapi.connector.ConnectorResponse;
import ai.octryx.capisco.moduleapi.connector.ConnectorRows;
import ai.octryx.capisco.moduleapi.connector.ConnectorTarget;
import ai.octryx.capisco.moduleapi.connector.OperationKind;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryConnector;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryReader;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * A PromQL store as a read-only connector with the pinned operations {@code instant}, {@code table} and {@code range},
 * tenant-filtered by {@link PromqlTenantRewriter} and limited to allowed metrics, labels and sizes. The settings and
 * the tenant rules are documented in the README of this repository. Its targets also feed the metric widgets.
 */
public class PrometheusConnector implements Connector, TelemetryConnector {

    /**
     * The label names that may leave the connector unless {@code app.connectors.prometheus.labels} names others, in the
     * order they build {@code series}: the common labels of Prometheus metrics and alerts.
     */
    public static final List<String> DEFAULT_LABELS = List.of("tenant", "job", "instance", "service", "status", "method",
            "code", "le", "quantile", "pod", "alertname", "alertstate", "severity");
    /** Most label names an operator may let through. */
    public static final int MAX_LABELS = 50;
    static final Pattern LABEL_NAME = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]{0,63}");
    /**
     * The metrics a tenant-scoped caller may read by default: none. Operations metrics must never reach such a caller,
     * so the list is opt-in through {@code app.connectors.prometheus.tenant-metrics} (exact names, or a prefix ending
     * in {@code *}).
     */
    public static final List<String> DEFAULT_TENANT_METRICS = List.of();
    public static final List<String> RANGES = List.of("15m", "1h", "6h", "24h", "7d", "30d");
    /**
     * {@code step=range}: one value per series for the whole period (bars, tables of a period) - a single instant query
     * at "now"; the query names its window with {@link #RANGE_VAR}.
     */
    public static final String WHOLE_RANGE = "range";
    /** In a range-operation query, replaced by the chosen (validated) range before the query is checked and sent. */
    public static final String RANGE_VAR = "$__range";
    public static final List<String> STEPS = List.of(WHOLE_RANGE, "15s", "30s", "1m", "2m", "5m", "10m", "15m", "30m", "1h", "3h", "6h", "12h", "1d");
    /** Points per series an automatic step aims at - enough for a chart, cheap for the store. */
    static final int TARGET_POINTS = 240;
    static final int MAX_QUERY = 4000;
    public static final String DEFAULT_TENANT_LABEL = "tenant";

    /**
     * Who is asking, as tenant keys: an empty Optional reaches every tenant (unrestricted); a set only these. Throwing
     * means nobody (no tenant, no session) - the connector refuses.
     */
    @FunctionalInterface
    public interface Scope {
        Optional<Set<String>> visibleTenantKeys();
    }

    public enum Mode { INSTANT, TABLE, RANGE }

    private final Scope scope;
    private final Function<String, String> tenantNames;
    private final List<String> tenantMetrics;
    private final int maxSeries;
    private final int maxPoints;
    private final int queryTimeoutS;
    private final long cacheMs;
    private final Clock clock;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private final List<String> labels;
    private final String tenantLabel;
    /** The label that names the service of a series in the metric widgets (setting {@code service-label}). */
    private String serviceLabel = "service";

    static List<String> labels(List<String> configured) {
        return labels(configured, DEFAULT_TENANT_LABEL);
    }

    /** The label names that may leave: the tenant label first, then the configured ones; invalid names refused. */
    static List<String> labels(List<String> configured, String tenantLabel) {
        var out = new java.util.LinkedHashSet<String>();
        out.add(tenantLabel);
        for (String l : configured == null ? DEFAULT_LABELS : configured) {
            if (l == null || l.isBlank()) continue;
            String name = l.trim();
            if (!LABEL_NAME.matcher(name).matches() || name.startsWith("__")) {
                throw new IllegalStateException("app.connectors." + ID + ".labels: invalid label name '" + name + "'");
            }
            out.add(name);
        }
        if (out.size() > MAX_LABELS) {
            throw new IllegalStateException("app.connectors." + ID + ".labels: at most " + MAX_LABELS + " label names");
        }
        return List.copyOf(out);
    }

    /** The label names that leave this connector. */
    public List<String> labels() {
        return labels;
    }

    private record Cached(ConnectorRows rows, long until) {}

    /**
     * Built from what the host offers: the caller's tenant scope, the tenant directory for names, and the settings
     * below {@code app.connectors.prometheus.} ({@code max-series} 200, {@code max-points} 1500,
     * {@code query-timeout-s} 8, {@code cache-ms} 10000, {@code tenant-metrics} none, {@code tenant-label} tenant).
     */
    public PrometheusConnector(ConnectorHost host) {
        this(() -> host.tenantScope().visibleTenantKeys(ModuleTenantKeyKind.PLATFORM_ID), new DirectoryNames(host.tenants()),
                intSetting(host, "max-series", 200), intSetting(host, "max-points", 1500),
                intSetting(host, "query-timeout-s", 8), intSetting(host, "cache-ms", 10000), Clock.systemUTC(),
                host.settingList(ID + ".tenant-metrics").orElse(DEFAULT_TENANT_METRICS),
                host.settingList(ID + ".labels").orElse(DEFAULT_LABELS),
                host.setting(ID + ".tenant-label").map(String::trim).orElse(DEFAULT_TENANT_LABEL));
        this.serviceLabel = host.setting(ID + ".service-label").map(String::trim).orElse("service");
    }

    @Override
    public TelemetryReader telemetry(ConnectorTarget target) {
        return new PrometheusTelemetry(this, target);
    }

    // what the metric reader shares with the operations: scope, labels, limits and the store's HTTP answers
    Set<String> callerTenants() { return CallerTenants.of(scope); }
    String tenantLabel() { return tenantLabel; }
    String serviceLabel() { return labels.contains(serviceLabel) ? serviceLabel : null; }
    int maxSeries() { return maxSeries; }
    int maxPoints() { return maxPoints; }
    int queryTimeoutS() { return queryTimeoutS; }
    boolean allowedForTenant(String metric) {
        return tenantMetrics.stream().anyMatch(m -> m.endsWith("*") ? metric.startsWith(m.substring(0, m.length() - 1)) : metric.equals(m));
    }

    static int intSetting(ConnectorHost host, String name, int fallback) {
        String value = host.setting(ID + "." + name).orElse(null);
        if (value == null) return fallback;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("app.connectors." + ID + "." + name + " is not a number");
        }
    }

    public PrometheusConnector(Scope scope, Function<String, String> tenantNames, int maxSeries, int maxPoints,
                               int queryTimeoutS, long cacheMs, Clock clock, List<String> tenantMetrics) {
        this(scope, tenantNames, maxSeries, maxPoints, queryTimeoutS, cacheMs, clock, tenantMetrics, DEFAULT_LABELS);
    }

    public PrometheusConnector(Scope scope, Function<String, String> tenantNames, int maxSeries, int maxPoints,
                               int queryTimeoutS, long cacheMs, Clock clock, List<String> tenantMetrics,
                               List<String> labels) {
        this(scope, tenantNames, maxSeries, maxPoints, queryTimeoutS, cacheMs, clock, tenantMetrics, labels, DEFAULT_TENANT_LABEL);
    }

    public PrometheusConnector(Scope scope, Function<String, String> tenantNames, int maxSeries, int maxPoints,
                               int queryTimeoutS, long cacheMs, Clock clock, List<String> tenantMetrics,
                               List<String> labels, String tenantLabel) {
        if (tenantLabel == null || !LABEL_NAME.matcher(tenantLabel).matches() || tenantLabel.startsWith("__")) {
            throw new IllegalStateException("app.connectors." + ID + ".tenant-label: invalid label name");
        }
        this.tenantLabel = tenantLabel;
        this.labels = labels(labels, tenantLabel);
        this.scope = scope;
        this.tenantNames = tenantNames == null ? k -> null : tenantNames;
        this.tenantMetrics = tenantMetrics == null ? List.of()
                : tenantMetrics.stream().map(String::trim).filter(m -> !m.isEmpty() && !m.equals("*")).toList();
        this.maxSeries = Math.max(1, maxSeries);
        this.maxPoints = Math.max(10, maxPoints);
        this.queryTimeoutS = Math.max(1, queryTimeoutS);
        this.cacheMs = Math.max(0, cacheMs);
        this.clock = clock;
    }

    /** The connector type id: targets name it, settings live below {@code app.connectors.prometheus.}. */
    public static final String ID = "prometheus";

    @Override public String id() { return ID; }
    @Override public String label() { return "Prometheus (PromQL, read-only)"; }

    @Override
    public Set<AuthMode> authModes() {
        return Set.of(AuthMode.NONE, AuthMode.BEARER_FILE, AuthMode.BASIC_FILES, AuthMode.BEARER, AuthMode.BASIC);
    }

    @Override
    public List<FixedOperation> fixedOperations() {
        return Arrays.stream(Mode.values()).map(m -> new FixedOperation(opId(m), OperationKind.READ, label(m))).toList();
    }

    /** Switched on per target: [{"id": "range"}, ...]; none listed = all three. */
    @Override
    public List<ConnectorOperation> operations(ConnectorTarget target) {
        var declared = target.operations();
        if (declared == null || declared.isEmpty()) {
            return Arrays.stream(Mode.values()).map(m -> (ConnectorOperation) new Op(m)).toList();
        }
        var out = new ArrayList<ConnectorOperation>();
        var seen = EnumSet.noneOf(Mode.class);
        for (Map<String, Object> n : declared) {
            String id = n == null || n.get("id") == null ? "" : String.valueOf(n.get("id"));
            Mode mode = Arrays.stream(Mode.values()).filter(m -> opId(m).equals(id)).findFirst()
                    .orElseThrow(() -> new ConnectorException(ConnectorException.BAD_REQUEST, "misconfigured", "Unknown PromQL operation " + id));
            if (!seen.add(mode)) throw new ConnectorException(ConnectorException.BAD_REQUEST, "misconfigured", "Duplicate PromQL operation " + id);
            out.add(new Op(mode));
        }
        return out;
    }

    static String opId(Mode m) {
        return m.name().toLowerCase(Locale.ROOT);
    }

    private static String label(Mode m) {
        return switch (m) {
            case INSTANT -> "Value (instant)";
            case TABLE -> "Table (per series)";
            case RANGE -> "Over time (range)";
        };
    }

    // ------------------------------------------------------------------ the operation

    List<ConnectorColumn> labelColumns() {
        var cols = new ArrayList<ConnectorColumn>();
        cols.add(new ConnectorColumn("time", ColumnType.timestamp, "Time"));
        cols.add(new ConnectorColumn("value", ColumnType.number, "Value"));
        cols.add(new ConnectorColumn("series", ColumnType.string, "Series"));
        cols.add(new ConnectorColumn("tenantName", ColumnType.string, "Tenant"));
        cols.add(new ConnectorColumn("metric", ColumnType.string, "Metric"));
        for (String l : labels) cols.add(new ConnectorColumn(l, ColumnType.string, l));
        return List.copyOf(cols);
    }

    private final class Op implements ConnectorOperation {
        private final Mode mode;

        Op(Mode mode) {
            this.mode = mode;
        }

        @Override public String id() { return opId(mode); }
        @Override public OperationKind kind() { return OperationKind.READ; }
        @Override public String label() { return PrometheusConnector.label(mode); }

        @Override
        public String description() {
            return "PromQL from the published page; tenants are limited to the visible ones on the server.";
        }

        @Override
        public List<ConnectorParam> params() {
            var params = new ArrayList<ConnectorParam>();
            params.add(new ConnectorParam("query", true, "PromQL query", null, MAX_QUERY));
            if (mode == Mode.RANGE) {
                params.add(new ConnectorParam("range", false, "Range", RANGES, 4));
                params.add(new ConnectorParam("step", false, "Step", STEPS, 5));
            }
            params.add(new ConnectorParam("tenant", false, "Tenant(s)", null, 400));
            return params;
        }

        @Override public List<ConnectorColumn> columns() { return labelColumns(); }

        /** The query must be the one the published page holds. */
        @Override public Set<String> pinnedParams() { return Set.of("query"); }

        @Override
        public ConnectorRows read(ConnectorCall call) {
            return PrometheusConnector.this.read(call.target(), mode, call.params(), call.limit(), call.host());
        }
    }

    // ------------------------------------------------------------------ reading

    /** {@code host}: a scheduled read of the host itself (no user) - every tenant, no metric list, no filter. */
    ConnectorRows read(ConnectorTarget target, Mode mode, Map<String, String> params, int limit, boolean host) {
        String query = params.get("query");
        if (query == null || query.isBlank() || query.length() > MAX_QUERY) {
            throw ConnectorException.invalidParams("A PromQL query is required");
        }
        if (mode == Mode.RANGE && query.contains(RANGE_VAR)) {
            String range = rangeOf(params);
            StepDurations.seconds(range); // a duration like 15m / 7d, nothing else reaches the query text
            query = query.replace(RANGE_VAR, range);
        }
        Set<String> visible = host ? null : CallerTenants.of(scope);
        if (visible != null) allowedForTenants(query);
        Set<String> keys = CallerTenants.narrow(visible, params.get("tenant"));
        String filter = keys == null ? null : PromqlTenantRewriter.matcher(tenantLabel, keys);
        if (filter != null) query = CallerTenants.restrict(query, filter);
        String key = String.join("\u0000", target.targetRef(), mode.name(), query, String.valueOf(params.get("range")),
                String.valueOf(params.get("step")), String.valueOf(filter), String.valueOf(limit));
        long now = clock.millis();
        var hit = cache.get(key);
        if (hit != null && hit.until() > now) return hit.rows();
        ConnectorRows rows = mode == Mode.RANGE ? range(target, query, params, filter, limit) : instant(target, mode, query, filter, limit);
        if (cacheMs > 0) {
            if (cache.size() > 500) cache.entrySet().removeIf(e -> e.getValue().until() <= now);
            if (cache.size() <= 500) cache.put(key, new Cached(rows, now + cacheMs));
        }
        return rows;
    }

    /** A tenant-scoped caller's query may only name metrics of the tenant list; refused otherwise, before anything is sent. */
    void allowedForTenants(String query) {
        Set<String> names;
        try {
            names = PromqlNames.of(query);
        } catch (PromqlNames.Unreadable e) {
            throw new ConnectorException(ConnectorException.FORBIDDEN, "metricNotAllowed", "Not readable for tenants: " + e.getMessage());
        }
        for (String name : names) {
            if (!allowedForTenant(name)) throw new ConnectorException(ConnectorException.FORBIDDEN, "metricNotAllowed", "Metric " + name + " is not shown to tenants");
        }
    }

    private ConnectorRows instant(ConnectorTarget target, Mode mode, String query, String filter, int limit) {
        long now = clock.instant().getEpochSecond();
        String path = "/api/v1/query?query=" + enc(query) + "&time=" + now + "&timeout=" + queryTimeoutS + "s" + extra(filter);
        Json data = fetch(target, path);
        String type = data.path("resultType").asText("");
        Json result = data.path("result");
        var rows = new ArrayList<Map<String, Object>>();
        switch (type) {
            case "scalar" -> rows.add(row(null, result));
            case "vector" -> {
                if (result.size() > maxSeries) throw tooMany(result.size());
                for (Json s : result) rows.add(row(s.path("metric"), s.path("value")));
            }
            default -> throw new ConnectorException(ConnectorException.BAD_REQUEST, "unexpectedAnswer",
                    "The query returns " + type + "; use the range operation for time series");
        }
        rows.sort(Comparator.comparing(r -> String.valueOf(r.get("series"))));
        if (mode == Mode.INSTANT && rows.size() > 1) {
            throw new ConnectorException(ConnectorException.BAD_REQUEST, "notSingle", "The query returns " + rows.size() + " series; one value expected");
        }
        boolean more = rows.size() > limit;
        var out = more ? rows.subList(0, limit) : rows;
        return new ConnectorRows(List.copyOf(out), more, opId(mode) + " series=" + rows.size() + scopeNote(filter));
    }

    private ConnectorRows range(ConnectorTarget target, String query, Map<String, String> params, String filter, int limit) {
        String range = rangeOf(params);
        long seconds = StepDurations.seconds(range);
        String requestedStep = params.get("step");
        if (WHOLE_RANGE.equals(requestedStep)) {
            // one instant evaluation at "now"; the window comes from $__range (a range query evaluates every window
            // branch at every step, which for wide windows can run into the query timeout)
            ConnectorRows rows = instant(target, Mode.TABLE, query, filter, limit);
            return new ConnectorRows(rows.rows(), rows.hasMore(), "range " + range + " step=range series=" + rows.rows().size() + scopeNote(filter));
        }
        boolean auto = requestedStep == null || requestedStep.isBlank();
        long step = auto ? StepDurations.nice(StepDurations.ceilDiv(seconds, TARGET_POINTS)) : StepDurations.seconds(requestedStep);
        if (seconds / step > maxPoints) step = StepDurations.nice(StepDurations.ceilDiv(seconds, maxPoints));
        List<Map<String, Object>> rows = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            rows = rangeOnce(target, query, filter, seconds, step);
            if (rows.size() <= limit || !auto || attempt == 1) break;
            long wider = StepDurations.nice(step * StepDurations.ceilDiv(rows.size(), limit));
            if (wider == step) break;
            step = wider;
        }
        boolean more = rows.size() > limit;
        long series = rows.stream().map(r -> r.get("series")).distinct().count();
        var out = more ? rows.subList(0, limit) : rows;
        return new ConnectorRows(List.copyOf(out), more, "range " + range + " step=" + step + "s series=" + series + scopeNote(filter));
    }

    private static String rangeOf(Map<String, String> params) {
        String range = params.get("range");
        return range == null || range.isBlank() ? "24h" : range;
    }

    private List<Map<String, Object>> rangeOnce(ConnectorTarget target, String query, String filter, long seconds, long step) {
        long now = clock.instant().getEpochSecond();
        long end = Math.floorDiv(now, step) * step;
        long start = end - seconds;
        String path = "/api/v1/query_range?query=" + enc(query) + "&start=" + start + "&end=" + end + "&step=" + step + "s"
                + "&timeout=" + queryTimeoutS + "s" + extra(filter);
        Json data = fetch(target, path);
        String type = data.path("resultType").asText("");
        if (!type.equals("matrix")) {
            throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "A range query answered " + type);
        }
        Json result = data.path("result");
        if (result.size() > maxSeries) throw tooMany(result.size());
        var rows = new ArrayList<Map<String, Object>>();
        for (Json s : result) {
            for (Json v : s.path("values")) rows.add(row(s.path("metric"), v));
        }
        // by time first, then series: a long table a chart pivots without reordering
        rows.sort(Comparator.comparing((Map<String, Object> r) -> String.valueOf(r.get("time")))
                .thenComparing(r -> String.valueOf(r.get("series"))));
        return rows;
    }

    Json fetch(ConnectorTarget target, String path) {
        return fetch(target, path, true);
    }

    /** The answer's data; {@code result} false for the label APIs, whose data is a plain list. */
    Json fetch(ConnectorTarget target, String path, boolean result) {
        ConnectorResponse response = target.send("GET", path, null);
        int s = response.status();
        Json root = null;
        if (response.json()) {
            try {
                root = Json.parse(response.text());
            } catch (RuntimeException e) {
                throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "The store answered unreadable JSON");
            }
        }
        if (s == 401 || s == 403) throw new ConnectorException(ConnectorException.FORBIDDEN, "upstreamDenied", "The store refused the login");
        if (s == 400 || s == 422) {
            String why = root == null ? "" : root.path("error").asText("");
            if (why.length() > 300) why = why.substring(0, 300) + "…";
            throw new ConnectorException(ConnectorException.BAD_REQUEST, "rejected", "The store refused the query" + (why.isEmpty() ? "" : ": " + why));
        }
        if (s == 503 || s == 504 || s == 429) throw new ConnectorException(ConnectorException.SERVICE_UNAVAILABLE, "unavailable", "The store is busy (" + s + ")");
        if (s < 200 || s > 299) throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unavailable", "The store answered " + s);
        if (root == null) throw new ConnectorException(ConnectorException.BAD_GATEWAY, "notJson", "The store did not answer JSON");
        if (!"success".equals(root.path("status").asText())) {
            throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "The store did not report success");
        }
        Json data = root.path("data");
        if (!result) {
            if (!data.isArray()) throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "The answer has no list");
            return data;
        }
        if (!data.path("result").isArray() && !"scalar".equals(data.path("resultType").asText())) {
            throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "The answer has no result");
        }
        return data;
    }

    /** One output row: [timestamp, "value"] plus the series' allowed labels. */
    private Map<String, Object> row(Json metric, Json sample) {
        var row = new LinkedHashMap<String, Object>();
        row.put("time", sample.isArray() && sample.size() == 2 ? SampleValues.time(sample.get(0)) : null);
        row.put("value", sample.isArray() && sample.size() == 2 ? SampleValues.number(sample.get(1)) : null);
        var labels = new LinkedHashMap<String, String>();
        for (String l : this.labels) {
            Json v = metric == null ? null : metric.get(l);
            labels.put(l, v == null || v.isNull() ? null : v.asText());
        }
        String tenant = labels.get(tenantLabel);
        String tenantName = tenant == null ? null : Objects.requireNonNullElse(tenantNames.apply(tenant), tenant);
        var parts = new ArrayList<String>();
        for (String l : this.labels) {
            String v = labels.get(l);
            if (v != null && !v.isEmpty()) parts.add(l.equals(tenantLabel) ? tenantName : v);
        }
        Json name = metric == null ? null : metric.get("__name__");
        String metricName = name == null || name.isNull() ? null : name.asText();
        row.put("series", parts.isEmpty() ? Objects.requireNonNullElse(metricName, "") : String.join(" · ", parts));
        row.put("tenantName", tenantName);
        row.put("metric", metricName);
        row.putAll(labels);
        return row;
    }

    ConnectorException tooMany(int n) {
        return new ConnectorException(ConnectorException.BAD_REQUEST, "tooManySeries", "The query returns " + n + " series; at most " + maxSeries);
    }

    static String extra(String filter) {
        return filter == null ? "" : "&extra_filters%5B%5D=" + enc("{" + filter + "}");
    }

    private static String scopeNote(String filter) {
        return filter == null ? "" : " tenants=" + filter;
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
