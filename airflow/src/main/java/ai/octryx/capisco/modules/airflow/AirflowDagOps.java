package ai.octryx.capisco.modules.airflow;

import ai.octryx.capisco.moduleapi.connector.*;

import java.util.*;

import static ai.octryx.capisco.modules.airflow.AirflowConnector.*;

/**
 * Where pipelines come from and what is wrong with them: the details and source code of a DAG, the files Airflow could
 * not load (import errors), and switching a DAG on or off.
 */
final class AirflowDagOps {

    private AirflowDagOps() {}

    static List<ConnectorOperation> operations() {
        return List.of(new Details(), new Source(), new ImportErrors(), new SetActive());
    }

    private abstract static class Read implements ConnectorOperation {
        @Override public OperationKind kind() { return OperationKind.READ; }
    }

    /** One DAG: its file, owners, schedule, state and when Airflow last parsed it. */
    private static final class Details extends Read {
        @Override public String id() { return "dag-details"; }
        @Override public String label() { return "Details of a pipeline"; }
        @Override public List<ConnectorParam> params() { return List.of(new ConnectorParam("dag", true, "DAG", null, 250)); }

        @Override
        public List<ConnectorColumn> columns() {
            return List.of(new ConnectorColumn("dag", ColumnType.string, "DAG"), new ConnectorColumn("file", ColumnType.string, "File"),
                    new ConnectorColumn("owners", ColumnType.string, "Owners"), new ConnectorColumn("schedule", ColumnType.string, "Schedule"),
                    new ConnectorColumn("active", ColumnType.bool, "Active"), new ConnectorColumn("parsed", ColumnType.timestamp, "Last parsed"),
                    new ConnectorColumn("bundle", ColumnType.string, "Source"), new ConnectorColumn("version", ColumnType.string, "Version"),
                    new ConnectorColumn("description", ColumnType.string, "Description"), new ConnectorColumn("params", ColumnType.string, "Parameters"));
        }

        @Override
        public ConnectorRows read(ConnectorCall call) {
            String dag = dag(call.params(), true);
            Json d = AirflowConnector.call(call.target(), "GET", "/dags/" + enc(dag) + "/details", null);
            var owners = new StringJoiner(", ");
            for (Json o : d.path("owners")) owners.add(o.asText(""));
            var params = new StringJoiner(", ");
            for (String k : d.path("params").keys()) params.add(k);
            var row = new LinkedHashMap<String, Object>();
            row.put("dag", d.path("dag_id").asText(""));
            row.put("file", text(d.path("relative_fileloc")) != null ? text(d.path("relative_fileloc")) : text(d.path("fileloc")));
            row.put("owners", owners.toString());
            row.put("schedule", text(d.path("timetable_description")));
            row.put("active", !"true".equals(d.path("is_paused").asText("")));
            row.put("parsed", text(d.path("last_parsed_time")));
            row.put("bundle", text(d.path("bundle_name")));
            row.put("version", text(d.path("bundle_version")));
            row.put("description", text(d.path("description")));
            row.put("params", params.toString());
            return new ConnectorRows(List.of(row), false, "Details of an Airflow DAG");
        }
    }

    /** The code of a DAG as Airflow parsed it. */
    private static final class Source extends Read {
        @Override public String id() { return "dag-source"; }
        @Override public String label() { return "Source code of a pipeline"; }
        @Override public List<ConnectorParam> params() { return List.of(new ConnectorParam("dag", true, "DAG", null, 250)); }
        @Override public List<ConnectorColumn> columns() { return List.of(new ConnectorColumn("code", ColumnType.string, "Code")); }

        @Override
        public ConnectorRows read(ConnectorCall call) {
            Json s = AirflowConnector.call(call.target(), "GET", "/dagSources/" + enc(dag(call.params(), true)), null);
            return new ConnectorRows(List.of(Map.of("code", s.path("content").asText(""))), false, "Source of an Airflow DAG");
        }
    }

    /** Files Airflow found but could not load, with the error. */
    private static final class ImportErrors extends Read {
        @Override public String id() { return "import-errors"; }
        @Override public String label() { return "Pipelines that failed to load"; }
        @Override public List<ConnectorParam> params() { return List.of(); }

        @Override
        public List<ConnectorColumn> columns() {
            return List.of(new ConnectorColumn("file", ColumnType.string, "File"), new ConnectorColumn("since", ColumnType.timestamp, "Since"),
                    new ConnectorColumn("error", ColumnType.string, "Error"), new ConnectorColumn("bundle", ColumnType.string, "Source"));
        }

        @Override
        public ConnectorRows read(ConnectorCall call) {
            Json answer = AirflowConnector.call(call.target(), "GET", "/importErrors?limit=" + limit(call), null);
            var rows = new ArrayList<Map<String, Object>>();
            for (Json e : answer.path("import_errors")) {
                var row = new LinkedHashMap<String, Object>();
                row.put("file", e.path("filename").asText(""));
                row.put("since", text(e.path("timestamp")));
                String trace = e.path("stack_trace").asText("");
                row.put("error", trace.length() > 4000 ? trace.substring(trace.length() - 4000) : trace);
                row.put("bundle", text(e.path("bundle_name")));
                rows.add(row);
            }
            return new ConnectorRows(rows, answer.path("total_entries").asDouble(0) > rows.size(), "Airflow import errors");
        }
    }

    /** Switches a DAG on (runs on its schedule and when started) or off. */
    private static final class SetActive implements ConnectorOperation {
        @Override public String id() { return "set-active"; }
        @Override public OperationKind kind() { return OperationKind.WRITE; }
        @Override public String label() { return "Switch a pipeline on or off"; }
        @Override public List<ConnectorColumn> columns() { return List.of(); }

        @Override
        public List<ConnectorParam> params() {
            return List.of(new ConnectorParam("dag", true, "DAG", null, 250),
                    new ConnectorParam("active", true, "Active", List.of("true", "false"), 5));
        }

        @Override
        public Map<String, Object> write(ConnectorCall call) {
            String dag = dag(call.params(), true);
            boolean active = "true".equals(call.params().get("active"));
            AirflowConnector.call(call.target(), "PATCH", "/dags/" + enc(dag) + "?update_mask=is_paused", JsonOut.write(Map.of("is_paused", !active)));
            return Map.of("dag", dag, "active", active);
        }
    }
}
