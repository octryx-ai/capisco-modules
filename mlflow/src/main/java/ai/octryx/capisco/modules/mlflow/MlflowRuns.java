package ai.octryx.capisco.modules.mlflow;

import ai.octryx.capisco.moduleapi.connector.*;

import java.util.*;

import static ai.octryx.capisco.modules.mlflow.MlflowConnector.*;

/** Experiments and their runs: metrics, parameters, the history of one metric and the artifacts of a run. */
final class MlflowRuns {

    private MlflowRuns() {}

    static List<ConnectorOperation> operations(MlflowConnector m) {
        return List.of(
                read("experiments", "Experiments", List.of(), List.of(
                        c("experiment", ColumnType.string, "Experiment"), c("id", ColumnType.string, "Id"),
                        c("updated", ColumnType.timestamp, "Last update"), c("state", ColumnType.string, "State"),
                        c("pipeline", ColumnType.string, "Training pipeline")),
                        call -> experiments(m, call)),
                read("runs", "Runs of an experiment", List.of(p("experiment", true, "Experiment")), List.of(
                        c("run", ColumnType.string, "Run"), c("name", ColumnType.string, "Name"),
                        c("experimentId", ColumnType.string, "Experiment id"),
                        c("status", ColumnType.string, "Status"), c("start", ColumnType.timestamp, "Started"),
                        c("seconds", ColumnType.number, "Duration (s)"), c("user", ColumnType.string, "By"),
                        c("primary", ColumnType.number, "Primary metric"), c("metrics", ColumnType.string, "Metrics"),
                        c("params", ColumnType.string, "Parameters"), c("model", ColumnType.string, "Registered as")),
                        call -> runs(m, call)),
                read("run-values", "Metrics, parameters and tags of a run", List.of(p("run", true, "Run")), List.of(
                        c("kind", ColumnType.string, "Kind"), c("key", ColumnType.string, "Name"),
                        c("value", ColumnType.string, "Value"), c("number", ColumnType.number, "Number")),
                        call -> runValues(m, call)),
                read("metric-history", "History of a metric of a run", List.of(p("run", true, "Run"), p("metric", false, "Metric")),
                        List.of(c("step", ColumnType.number, "Step"), c("time", ColumnType.timestamp, "Time"),
                                c("value", ColumnType.number, "Value"), c("metric", ColumnType.string, "Metric")),
                        call -> history(m, call)),
                read("artifacts", "Artifacts of a run", List.of(p("run", true, "Run"), p("path", false, "Folder")), List.of(
                        c("path", ColumnType.string, "Path"), c("folder", ColumnType.bool, "Folder"),
                        c("bytes", ColumnType.number, "Size (bytes)")),
                        call -> artifacts(m, call)));
    }

    private static ConnectorRows experiments(MlflowConnector m, ConnectorCall call) {
        Json answer = m.call(call.target(), "GET", "/experiments/search?max_results=" + Math.min(call.limit() + 1, 1000), null);
        var rows = new ArrayList<Map<String, Object>>();
        for (Json e : answer.path("experiments")) {
            var row = new LinkedHashMap<String, Object>();
            row.put("experiment", e.path("name").asText(""));
            row.put("id", e.path("experiment_id").asText(""));
            row.put("updated", time(e.path("last_update_time")));
            row.put("state", e.path("lifecycle_stage").asText(""));
            // the pipeline that trains this experiment's models (experiment tag capisco.pipeline), for "Train a new version"
            row.put("pipeline", pairs(e.path("tags")).getOrDefault("capisco.pipeline", ""));
            rows.add(row);
        }
        rows.sort(Comparator.comparing((Map<String, Object> r) -> String.valueOf(r.get("updated"))).reversed());
        return MlflowConnector.rows(rows, call.limit(), "MLflow experiments");
    }

    /** The id of an experiment by its name. */
    static String experimentId(MlflowConnector m, ConnectorTarget target, String name) {
        return m.call(target, "GET", "/experiments/get-by-name?experiment_name=" + enc(name), null)
                .path("experiment").path("experiment_id").asText("");
    }

    private static ConnectorRows runs(MlflowConnector m, ConnectorCall call) {
        String id = experimentId(m, call.target(), param(call, "experiment", NAME, true));
        Json answer = m.call(call.target(), "POST", "/runs/search", Map.of("experiment_ids", List.of(id),
                "max_results", Math.min(call.limit() + 1, 1000), "order_by", List.of("attributes.start_time DESC")));
        var rows = new ArrayList<Map<String, Object>>();
        for (Json r : answer.path("runs")) rows.add(runRow(m, r));
        return MlflowConnector.rows(rows, call.limit(), "Runs of an MLflow experiment");
    }

    static Map<String, Object> runRow(MlflowConnector m, Json r) {
        Json info = r.path("info");
        Map<String, String> metrics = pairs(r.path("data").path("metrics"));
        Map<String, String> params = pairs(r.path("data").path("params"));
        Map<String, String> tags = pairs(r.path("data").path("tags"));
        var row = new LinkedHashMap<String, Object>();
        row.put("run", info.path("run_id").asText(""));
        row.put("name", info.path("run_name").asText(""));
        row.put("experimentId", info.path("experiment_id").asText(""));
        row.put("status", info.path("status").asText(""));
        row.put("start", time(info.path("start_time")));
        row.put("seconds", seconds(info.path("start_time"), info.path("end_time")));
        row.put("user", info.path("user_id").asText(""));
        String primary = metrics.get(m.primaryMetric);
        row.put("primary", primary == null ? null : Double.valueOf(primary));
        row.put("metrics", summary(metrics, 8));
        row.put("params", summary(params, 8));
        String logged = tags.getOrDefault("mlflow.log-model.history", "");
        row.put("model", logged.isEmpty() ? "" : "logged model");
        return row;
    }

    private static ConnectorRows runValues(MlflowConnector m, ConnectorCall call) {
        String run = param(call, "run", RUN, true);
        Json data = m.call(call.target(), "GET", "/runs/get?run_id=" + run, null).path("run").path("data");
        var rows = new ArrayList<Map<String, Object>>();
        add(rows, "metric", pairs(data.path("metrics")), true);
        add(rows, "parameter", pairs(data.path("params")), false);
        var tags = new TreeMap<>(pairs(data.path("tags")));
        tags.keySet().removeIf(k -> k.startsWith("mlflow.") && !k.equals("mlflow.runName") && !k.equals("mlflow.source.name"));
        add(rows, "tag", tags, false);
        return MlflowConnector.rows(rows, call.limit(), "Values of an MLflow run");
    }

    private static void add(List<Map<String, Object>> rows, String kind, Map<String, String> values, boolean numeric) {
        values.forEach((k, v) -> {
            var row = new LinkedHashMap<String, Object>();
            row.put("kind", kind);
            row.put("key", k);
            row.put("value", v);
            Double n = null;
            if (numeric) {
                try { n = Double.valueOf(v); } catch (NumberFormatException ignored) { n = null; }
            }
            row.put("number", n);
            rows.add(row);
        });
    }

    private static ConnectorRows history(MlflowConnector m, ConnectorCall call) {
        String run = param(call, "run", RUN, true);
        String metric = param(call, "metric", KEY, false);
        if (metric.isEmpty()) metric = m.primaryMetric;
        Json answer = m.call(call.target(), "GET", "/metrics/get-history?run_id=" + run + "&metric_key=" + enc(metric)
                + "&max_results=" + Math.min(call.limit() + 1, 25000), null);
        var rows = new ArrayList<Map<String, Object>>();
        for (Json p : answer.path("metrics")) {
            var row = new LinkedHashMap<String, Object>();
            row.put("step", p.path("step").asDouble(0));
            row.put("time", time(p.path("timestamp")));
            row.put("value", p.path("value").asDouble(0));
            row.put("metric", metric);
            rows.add(row);
        }
        return MlflowConnector.rows(rows, call.limit(), "History of an MLflow metric");
    }

    private static ConnectorRows artifacts(MlflowConnector m, ConnectorCall call) {
        String run = param(call, "run", RUN, true);
        String path = param(call, "path", KEY, false);
        if (path.contains("..")) throw ConnectorException.invalidParams("Not a folder of the run");
        Json answer = m.call(call.target(), "GET", "/artifacts/list?run_id=" + run + (path.isEmpty() ? "" : "&path=" + enc(path)), null);
        var rows = new ArrayList<Map<String, Object>>();
        for (Json f : answer.path("files")) {
            var row = new LinkedHashMap<String, Object>();
            row.put("path", f.path("path").asText(""));
            row.put("folder", "true".equals(f.path("is_dir").asText("")));
            row.put("bytes", f.path("file_size").isNumber() ? f.path("file_size").asDouble(0) : null);
            rows.add(row);
        }
        return MlflowConnector.rows(rows, call.limit(), "Artifacts of an MLflow run");
    }
}
