package ai.octryx.capisco.modules.airflow;

import ai.octryx.capisco.moduleapi.connector.*;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static ai.octryx.capisco.modules.airflow.AirflowConnector.*;

/**
 * How the pipelines did lately: per pipeline the runs of the last hours (default 24), how many failed, the success
 * rate, the state and time of the last run, and since when it fails (the oldest failure after the last success).
 */
final class AirflowHealth implements ConnectorOperation {

    private static final int MAX_RUNS = 5000;

    @Override public String id() { return "health"; }
    @Override public OperationKind kind() { return OperationKind.READ; }
    @Override public String label() { return "How the pipelines did lately"; }

    @Override
    public List<ConnectorParam> params() {
        return List.of(new ConnectorParam("hours", false, "Hours back (default 24, at most 2160)", null, 4),
                new ConnectorParam("only", false, "Only these", List.of("failing"), 10));
    }

    @Override
    public List<ConnectorColumn> columns() {
        return List.of(new ConnectorColumn("dag", ColumnType.string, "Pipeline"), new ConnectorColumn("runs", ColumnType.number, "Runs"),
                new ConnectorColumn("failed", ColumnType.number, "Failed"), new ConnectorColumn("succeeded", ColumnType.number, "Succeeded"),
                new ConnectorColumn("running", ColumnType.number, "Running"), new ConnectorColumn("successRate", ColumnType.number, "Success rate (%)"),
                new ConnectorColumn("lastState", ColumnType.string, "Last run"), new ConnectorColumn("lastRun", ColumnType.timestamp, "Last run at"),
                new ConnectorColumn("failingSince", ColumnType.timestamp, "Failing since"));
    }

    @Override
    public ConnectorRows read(ConnectorCall call) {
        int hours;
        try {
            String h = call.params().getOrDefault("hours", "").strip();
            hours = h.isEmpty() ? 24 : Integer.parseInt(h);
        } catch (NumberFormatException e) {
            throw ConnectorException.invalidParams("hours is a whole number");
        }
        if (hours < 1 || hours > 2160) throw ConnectorException.invalidParams("hours is between 1 and 2160");
        String since = Instant.now().minus(hours, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS).toString();
        // newest first, page by page
        var runs = new ArrayList<Json>();
        for (int offset = 0; offset < MAX_RUNS; offset += 100) {
            Json page = AirflowConnector.call(call.target(), "GET", "/dags/~/dagRuns?limit=100&offset=" + offset
                    + "&order_by=-start_date&start_date_gte=" + enc(since), null);
            int n = 0;
            for (Json r : page.path("dag_runs")) {
                runs.add(r);
                n++;
            }
            if (n < 100) break;
        }
        var byDag = new TreeMap<String, List<Json>>();
        for (Json r : runs) byDag.computeIfAbsent(r.path("dag_id").asText(""), k -> new ArrayList<>()).add(r);
        var rows = new ArrayList<Map<String, Object>>();
        boolean failing = "failing".equals(call.params().get("only"));
        byDag.forEach((dag, list) -> {
            Map<String, Object> row = row(dag, list);
            if (!failing || row.get("failingSince") != null) rows.add(row);
        });
        rows.sort(Comparator.comparing((Map<String, Object> r) -> -((Number) r.get("failed")).doubleValue())
                .thenComparing(r -> String.valueOf(r.get("dag"))));
        boolean more = rows.size() > call.limit();
        return new ConnectorRows(more ? rows.subList(0, call.limit()) : rows, more, "Airflow runs per pipeline, last " + hours + " h");
    }

    /** One pipeline's runs, newest first. */
    static Map<String, Object> row(String dag, List<Json> runs) {
        int failed = 0, ok = 0, running = 0;
        String failingSince = null;
        boolean streak = true;
        for (Json r : runs) {
            String state = r.path("state").asText("");
            if ("failed".equals(state)) failed++;
            else if ("success".equals(state)) ok++;
            else running++;
            if (streak && "failed".equals(state)) failingSince = text(r.path("start_date"));
            else if ("success".equals(state)) streak = false;
        }
        var row = new LinkedHashMap<String, Object>();
        row.put("dag", dag);
        row.put("runs", (double) runs.size());
        row.put("failed", (double) failed);
        row.put("succeeded", (double) ok);
        row.put("running", (double) running);
        row.put("successRate", ok + failed == 0 ? null : Math.round(1000.0 * ok / (ok + failed)) / 10.0);
        row.put("lastState", runs.get(0).path("state").asText(""));
        row.put("lastRun", text(runs.get(0).path("start_date")));
        row.put("failingSince", "failed".equals(runs.get(0).path("state").asText("")) ? failingSince : null);
        return row;
    }
}
