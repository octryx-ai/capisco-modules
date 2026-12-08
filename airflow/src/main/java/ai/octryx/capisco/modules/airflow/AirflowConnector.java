package ai.octryx.capisco.modules.airflow;

import ai.octryx.capisco.moduleapi.connector.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Apache Airflow 3 over its REST API v2 with a bearer token: DAGs, their runs and the tasks of a run (with the worker
 * pod, whose logs the log widgets show), and triggering a run with a configuration.
 */
public class AirflowConnector implements Connector {

    public static final String ID = "airflow";
    static final Pattern DAG = Pattern.compile("[A-Za-z0-9_.-]{1,250}");
    static final Pattern RUN = Pattern.compile("[A-Za-z0-9_.:+~-]{1,250}");
    static final List<String> STATES = List.of("queued", "running", "success", "failed");

    @Override public String id() { return ID; }
    @Override public String label() { return "Apache Airflow (pipelines)"; }

    @Override
    public Set<AuthMode> authModes() {
        return Set.of(AuthMode.BEARER_FILE, AuthMode.BEARER);
    }

    @Override
    public List<FixedOperation> fixedOperations() {
        return List.of(new FixedOperation("dags", OperationKind.READ, "Pipelines (DAGs)"),
                new FixedOperation("runs", OperationKind.READ, "Runs"),
                new FixedOperation("tasks", OperationKind.READ, "Tasks of a run"),
                new FixedOperation("trigger", OperationKind.WRITE, "Start a run"),
                new FixedOperation("dag-details", OperationKind.READ, "Details of a pipeline"),
                new FixedOperation("dag-source", OperationKind.READ, "Source code of a pipeline"),
                new FixedOperation("import-errors", OperationKind.READ, "Pipelines that failed to load"),
                new FixedOperation("set-active", OperationKind.WRITE, "Switch a pipeline on or off"),
                new FixedOperation("health", OperationKind.READ, "How the pipelines did lately"));
    }

    @Override
    public List<ConnectorOperation> operations(ConnectorTarget target) {
        var ops = new ArrayList<ConnectorOperation>(List.of(new Dags(), new Runs(), new Tasks(), new Trigger()));
        ops.addAll(AirflowDagOps.operations());
        ops.add(new AirflowHealth());
        return ops;
    }

    static Json call(ConnectorTarget target, String method, String path, String body) {
        ConnectorResponse r = target.send(method, "/api/v2" + path, body == null ? null : body.getBytes(StandardCharsets.UTF_8));
        int s = r.status();
        if (s == 401 || s == 403) throw new ConnectorException(ConnectorException.FORBIDDEN, "upstreamDenied", "Airflow refused the token");
        if (s == 404) throw new ConnectorException(ConnectorException.NOT_FOUND, "notFound", "Airflow does not know " + path.replaceAll("\\?.*", ""));
        if (s == 400 || s == 409 || s == 422) {
            throw new ConnectorException(ConnectorException.BAD_REQUEST, "rejected", "Airflow refused the request: " + detail(r.text()));
        }
        if (s == 429 || s == 503) throw new ConnectorException(ConnectorException.SERVICE_UNAVAILABLE, "unavailable", "Airflow is busy (" + s + ")");
        if (s < 200 || s > 299) throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unavailable", "Airflow answered " + s);
        try {
            return Json.parse(r.text());
        } catch (RuntimeException e) {
            throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "Airflow answered unreadable JSON");
        }
    }

    private static String detail(String text) {
        try {
            String d = Json.parse(text).path("detail").asText("");
            return d.length() > 200 ? d.substring(0, 200) + "…" : d;
        } catch (RuntimeException e) {
            return "";
        }
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    static String dag(Map<String, String> params, boolean required) {
        String d = params.getOrDefault("dag", "").strip();
        if (d.isEmpty() && !required) return "~";
        if (!DAG.matcher(d).matches()) throw ConnectorException.invalidParams("Not a DAG id: " + d);
        return d;
    }

    static String text(Json j) {
        String t = j.asText("");
        return t.isEmpty() || "null".equals(t) ? null : t;
    }

    /** Seconds between two ISO times; null while one of them is missing. */
    static Double seconds(Json start, Json end) {
        String a = text(start), b = text(end);
        if (a == null || b == null) return null;
        try {
            return Duration.between(OffsetDateTime.parse(a), OffsetDateTime.parse(b)).toMillis() / 1000.0;
        } catch (RuntimeException e) {
            return null;
        }
    }

    static int limit(ConnectorCall call) {
        return Math.max(1, Math.min(call.limit(), 500));
    }

    /** The DAGs, with schedule, state and the next planned run. */
    private static final class Dags implements ConnectorOperation {
        @Override public String id() { return "dags"; }
        @Override public OperationKind kind() { return OperationKind.READ; }
        @Override public String label() { return "Pipelines (DAGs)"; }
        @Override public List<ConnectorParam> params() { return List.of(new ConnectorParam("tag", false, "Tag", null, 100)); }

        @Override
        public List<ConnectorColumn> columns() {
            return List.of(new ConnectorColumn("dag", ColumnType.string, "DAG"),
                    new ConnectorColumn("name", ColumnType.string, "Name"),
                    new ConnectorColumn("description", ColumnType.string, "Description"),
                    new ConnectorColumn("schedule", ColumnType.string, "Schedule"),
                    new ConnectorColumn("paused", ColumnType.bool, "Paused"),
                    new ConnectorColumn("tags", ColumnType.string, "Tags"),
                    new ConnectorColumn("nextRun", ColumnType.timestamp, "Next run"));
        }

        @Override
        public ConnectorRows read(ConnectorCall call) {
            String tag = call.params().getOrDefault("tag", "").strip();
            Json answer = call(call.target(), "GET", "/dags?limit=" + limit(call) + "&order_by=dag_id"
                    + (tag.isEmpty() ? "" : "&tags=" + enc(tag)), null);
            var rows = new ArrayList<Map<String, Object>>();
            for (Json d : answer.path("dags")) {
                var row = new LinkedHashMap<String, Object>();
                row.put("dag", d.path("dag_id").asText(""));
                row.put("name", Optional.ofNullable(text(d.path("dag_display_name"))).orElse(d.path("dag_id").asText("")));
                row.put("description", text(d.path("description")));
                row.put("schedule", text(d.path("timetable_description")));
                row.put("paused", "true".equals(d.path("is_paused").asText("")));
                var tags = new StringJoiner(", ");
                for (Json t : d.path("tags")) tags.add(t.path("name").asText(""));
                row.put("tags", tags.toString());
                row.put("nextRun", text(d.path("next_dagrun_logical_date")));
                rows.add(row);
            }
            long total = (long) answer.path("total_entries").asDouble(0);
            return new ConnectorRows(rows, total > rows.size(), "Airflow DAGs");
        }
    }

    /** Runs, newest first: of one DAG or of all. */
    private static final class Runs implements ConnectorOperation {
        @Override public String id() { return "runs"; }
        @Override public OperationKind kind() { return OperationKind.READ; }
        @Override public String label() { return "Runs"; }

        @Override
        public List<ConnectorParam> params() {
            return List.of(new ConnectorParam("dag", false, "DAG (empty = all)", null, 250),
                    new ConnectorParam("state", false, "State", STATES, 10));
        }

        @Override
        public List<ConnectorColumn> columns() {
            return List.of(new ConnectorColumn("dag", ColumnType.string, "DAG"),
                    new ConnectorColumn("run", ColumnType.string, "Run"),
                    new ConnectorColumn("state", ColumnType.string, "State"),
                    new ConnectorColumn("type", ColumnType.string, "Started by"),
                    new ConnectorColumn("start", ColumnType.timestamp, "Start"),
                    new ConnectorColumn("end", ColumnType.timestamp, "End"),
                    new ConnectorColumn("seconds", ColumnType.number, "Duration (s)"),
                    new ConnectorColumn("conf", ColumnType.json, "Configuration"));
        }

        @Override
        public ConnectorRows read(ConnectorCall call) {
            String state = call.params().getOrDefault("state", "").strip();
            String dag = dag(call.params(), false);
            Json answer = call(call.target(), "GET", "/dags/" + ("~".equals(dag) ? dag : enc(dag)) + "/dagRuns?limit=" + limit(call)
                    + "&order_by=-run_after" + (state.isEmpty() ? "" : "&state=" + enc(state)), null);
            var rows = new ArrayList<Map<String, Object>>();
            for (Json r : answer.path("dag_runs")) {
                var row = new LinkedHashMap<String, Object>();
                row.put("dag", r.path("dag_id").asText(""));
                row.put("run", r.path("dag_run_id").asText(""));
                row.put("state", r.path("state").asText(""));
                row.put("type", r.path("run_type").asText(""));
                row.put("start", text(r.path("start_date")));
                row.put("end", text(r.path("end_date")));
                row.put("seconds", seconds(r.path("start_date"), r.path("end_date")));
                row.put("conf", r.path("conf").size() == 0 ? null : JsonOut.write(r.path("conf").toPlain()));
                rows.add(row);
            }
            long total = (long) answer.path("total_entries").asDouble(0);
            return new ConnectorRows(rows, total > rows.size(), "Airflow runs");
        }
    }

    /** The tasks of one run with their state and the worker pod they ran in. */
    private static final class Tasks implements ConnectorOperation {
        @Override public String id() { return "tasks"; }
        @Override public OperationKind kind() { return OperationKind.READ; }
        @Override public String label() { return "Tasks of a run"; }

        @Override
        public List<ConnectorParam> params() {
            return List.of(new ConnectorParam("dag", true, "DAG", null, 250), new ConnectorParam("run", true, "Run", null, 250));
        }

        @Override
        public List<ConnectorColumn> columns() {
            return List.of(new ConnectorColumn("task", ColumnType.string, "Task"),
                    new ConnectorColumn("state", ColumnType.string, "State"),
                    new ConnectorColumn("try", ColumnType.number, "Try"),
                    new ConnectorColumn("start", ColumnType.timestamp, "Start"),
                    new ConnectorColumn("end", ColumnType.timestamp, "End"),
                    new ConnectorColumn("seconds", ColumnType.number, "Duration (s)"),
                    new ConnectorColumn("pod", ColumnType.string, "Worker pod"),
                    new ConnectorColumn("operator", ColumnType.string, "Operator"));
        }

        @Override
        public ConnectorRows read(ConnectorCall call) {
            // a run id passed through a page link may arrive with its "+" (of "+00:00") decoded to a space
            String run = call.params().getOrDefault("run", "").strip().replace(' ', '+');
            if (!RUN.matcher(run).matches()) throw ConnectorException.invalidParams("Not a run id: " + run);
            Json answer = call(call.target(), "GET", "/dags/" + enc(dag(call.params(), true)) + "/dagRuns/" + enc(run)
                    + "/taskInstances?limit=" + limit(call), null);
            var rows = new ArrayList<Map<String, Object>>();
            for (Json t : answer.path("task_instances")) {
                var row = new LinkedHashMap<String, Object>();
                row.put("task", t.path("task_id").asText(""));
                row.put("state", text(t.path("state")));
                row.put("try", t.path("try_number").asDouble(0));
                row.put("start", text(t.path("start_date")));
                row.put("end", text(t.path("end_date")));
                row.put("seconds", seconds(t.path("start_date"), t.path("end_date")));
                row.put("pod", text(t.path("hostname")));
                row.put("operator", text(t.path("operator")));
                rows.add(row);
            }
            rows.sort(Comparator.comparing((Map<String, Object> r) -> String.valueOf(r.get("start"))));
            long total = (long) answer.path("total_entries").asDouble(0);
            return new ConnectorRows(rows, total > rows.size(), "Tasks of an Airflow run");
        }
    }

    /** Starts a run now, with an optional JSON configuration (the DAG's params). */
    private static final class Trigger implements ConnectorOperation {
        @Override public String id() { return "trigger"; }
        @Override public OperationKind kind() { return OperationKind.WRITE; }
        @Override public String label() { return "Start a run"; }

        @Override
        public List<ConnectorParam> params() {
            return List.of(new ConnectorParam("dag", true, "DAG", null, 250),
                    new ConnectorParam("conf", false, "Configuration (JSON object)", null, 8000),
                    new ConnectorParam("note", false, "Note", null, 1000));
        }

        @Override public List<ConnectorColumn> columns() { return List.of(); }

        @Override
        public Map<String, Object> write(ConnectorCall call) {
            String dag = dag(call.params(), true);
            var body = new LinkedHashMap<String, Object>();
            body.put("logical_date", null);
            String conf = call.params().getOrDefault("conf", "").strip();
            if (!conf.isEmpty()) {
                Json parsed;
                try {
                    parsed = Json.parse(conf);
                } catch (RuntimeException e) {
                    throw ConnectorException.invalidParams("The configuration is not JSON");
                }
                if (!parsed.isObject()) throw ConnectorException.invalidParams("The configuration must be a JSON object");
                body.put("conf", parsed.toPlain());
            }
            String note = call.params().getOrDefault("note", "").strip();
            if (!note.isEmpty()) body.put("note", note);
            Json run = call(call.target(), "POST", "/dags/" + enc(dag) + "/dagRuns", JsonOut.write(body));
            return Map.of("dag", dag, "run", run.path("dag_run_id").asText(""), "state", run.path("state").asText("queued"));
        }
    }
}
