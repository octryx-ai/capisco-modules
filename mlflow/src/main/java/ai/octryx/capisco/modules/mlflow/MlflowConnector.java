package ai.octryx.capisco.modules.mlflow;

import ai.octryx.capisco.moduleapi.connector.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * MLflow over its REST API: experiments and their runs with metrics, parameters, metric histories and artifacts, the
 * registered models with their versions (and the metrics of the run behind each), and moving an alias (e.g.
 * {@code production}) to a version. Settings below {@code app.connectors.mlflow.}: {@code primary-metric} (default
 * {@code auc}), shown as its own column; {@code base-path} (default empty) when MLflow serves below a prefix.
 */
public class MlflowConnector implements Connector {

    public static final String ID = "mlflow";
    static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.\\- ]{1,200}");
    static final Pattern RUN = Pattern.compile("[0-9a-f]{32}");
    static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.\\-/ ]{1,250}");
    static final Pattern VERSION = Pattern.compile("[0-9]{1,9}");
    static final Pattern ALIAS = Pattern.compile("[a-z][a-z0-9_-]{0,62}");

    final String primaryMetric;
    final String basePath;

    public MlflowConnector(ConnectorHost host) {
        this(host.setting(ID + ".primary-metric").orElse("auc").trim(), host.setting(ID + ".base-path").orElse("").trim());
    }

    MlflowConnector(String primaryMetric, String basePath) {
        if (!KEY.matcher(primaryMetric).matches()) throw new IllegalStateException("app.connectors.mlflow.primary-metric: not a metric name");
        if (!basePath.isEmpty() && !basePath.matches("/[A-Za-z0-9/_-]*")) throw new IllegalStateException("app.connectors.mlflow.base-path: not a path");
        this.primaryMetric = primaryMetric;
        this.basePath = basePath.endsWith("/") ? basePath.substring(0, basePath.length() - 1) : basePath;
    }

    @Override public String id() { return ID; }
    @Override public String label() { return "MLflow (experiments and models)"; }
    @Override public Set<AuthMode> authModes() { return Set.of(AuthMode.NONE, AuthMode.BEARER_FILE, AuthMode.BASIC_FILES, AuthMode.BEARER, AuthMode.BASIC); }

    @Override
    public List<FixedOperation> fixedOperations() {
        return operations(null).stream().map(o -> new FixedOperation(o.id(), o.kind(), o.label())).toList();
    }

    @Override
    public List<ConnectorOperation> operations(ConnectorTarget target) {
        var ops = new ArrayList<ConnectorOperation>(MlflowRuns.operations(this));
        ops.addAll(MlflowRegistry.operations(this));
        return ops;
    }

    /** One call to the REST API ({@code /api/2.0/mlflow/...}); answers the parsed body. */
    Json call(ConnectorTarget target, String method, String path, Object body) {
        byte[] bytes = body == null ? null : JsonOut.write(body).getBytes(StandardCharsets.UTF_8);
        ConnectorResponse r = target.send(method, basePath + "/api/2.0/mlflow" + path, bytes);
        int s = r.status();
        if (s == 401 || s == 403) throw new ConnectorException(ConnectorException.FORBIDDEN, "upstreamDenied", "MLflow refused the login");
        if (s == 404) throw new ConnectorException(ConnectorException.NOT_FOUND, "notFound", "MLflow does not know it: " + message(r.text()));
        if (s == 400) throw new ConnectorException(ConnectorException.BAD_REQUEST, "rejected", "MLflow refused the request: " + message(r.text()));
        if (s == 429 || s == 503) throw new ConnectorException(ConnectorException.SERVICE_UNAVAILABLE, "unavailable", "MLflow is busy (" + s + ")");
        if (s < 200 || s > 299) throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unavailable", "MLflow answered " + s);
        try {
            String text = r.text().strip();
            return Json.parse(text.isEmpty() ? "{}" : text);
        } catch (RuntimeException e) {
            throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "MLflow answered unreadable JSON");
        }
    }

    private static String message(String text) {
        try {
            String m = Json.parse(text).path("message").asText("");
            return m.length() > 200 ? m.substring(0, 200) + "…" : m;
        } catch (RuntimeException e) {
            return "";
        }
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    static String param(ConnectorCall call, String name, Pattern pattern, boolean required) {
        String v = call.params().getOrDefault(name, "").strip();
        if (v.isEmpty() && !required) return "";
        if (!pattern.matcher(v).matches()) throw ConnectorException.invalidParams("Not a valid " + name + ": " + v);
        return v;
    }

    /** Epoch milliseconds as an ISO time; null when absent. */
    static String time(Json millis) {
        double v = millis.asDouble(0);
        return v <= 0 ? null : Instant.ofEpochMilli((long) v).toString();
    }

    static Double seconds(Json start, Json end) {
        double a = start.asDouble(0), b = end.asDouble(0);
        return a > 0 && b > 0 ? (b - a) / 1000.0 : null;
    }

    /** key -> value of an MLflow list of {key, value} pairs. */
    static Map<String, String> pairs(Json list) {
        var out = new TreeMap<String, String>();
        for (Json p : list) out.put(p.path("key").asText(""), p.path("value").asText(""));
        return out;
    }

    static String summary(Map<String, String> values, int max) {
        var j = new StringJoiner(" · ");
        values.entrySet().stream().limit(max).forEach(e -> j.add(e.getKey() + " " + shorten(e.getValue())));
        return j.toString();
    }

    private static String shorten(String v) {
        try {
            double d = Double.parseDouble(v);
            return d == Math.rint(d) && Math.abs(d) < 1e15 ? String.valueOf((long) d) : String.format(Locale.ROOT, "%.4g", d);
        } catch (NumberFormatException e) {
            return v.length() > 40 ? v.substring(0, 40) + "…" : v;
        }
    }

    static ConnectorParam p(String name, boolean required, String label) {
        return new ConnectorParam(name, required, label, null, 250);
    }

    static ConnectorColumn c(String name, ColumnType type, String label) {
        return new ConnectorColumn(name, type, label);
    }

    /** A read operation from its parts. */
    static ConnectorOperation read(String id, String label, List<ConnectorParam> params, List<ConnectorColumn> columns,
                                   Function<ConnectorCall, ConnectorRows> body) {
        return new ConnectorOperation() {
            @Override public String id() { return id; }
            @Override public OperationKind kind() { return OperationKind.READ; }
            @Override public String label() { return label; }
            @Override public List<ConnectorParam> params() { return params; }
            @Override public List<ConnectorColumn> columns() { return columns; }
            @Override public ConnectorRows read(ConnectorCall call) { return body.apply(call); }
        };
    }

    static ConnectorRows rows(List<Map<String, Object>> rows, int limit, String what) {
        boolean more = rows.size() > limit;
        return new ConnectorRows(more ? new ArrayList<>(rows.subList(0, limit)) : rows, more, what);
    }
}
