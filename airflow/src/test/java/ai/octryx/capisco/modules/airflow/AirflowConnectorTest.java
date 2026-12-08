package ai.octryx.capisco.modules.airflow;

import ai.octryx.capisco.moduleapi.connector.ConnectorCall;
import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.connector.ConnectorOperation;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AirflowConnectorTest extends StandIn {

    private final AirflowConnector airflow = new AirflowConnector();

    private ConnectorOperation op(String id) {
        return airflow.operations(target()).stream().filter(o -> o.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void listsDags() {
        answer("GET /api/v2/dags?limit=50&order_by=dag_id", 200, """
                {"dags":[{"dag_id":"lakehouse_demo","dag_display_name":"lakehouse_demo","description":null,"is_paused":false,
                  "timetable_description":"Never, external triggers only","tags":[{"name":"example"},{"name":"capisco"}],
                  "next_dagrun_logical_date":null}],"total_entries":1}""");
        var rows = op("dags").read(new ConnectorCall(target(), Map.of(), 50));
        assertFalse(rows.hasMore());
        var d = rows.rows().get(0);
        assertEquals("lakehouse_demo", d.get("dag"));
        assertEquals(false, d.get("paused"));
        assertEquals("example, capisco", d.get("tags"));
    }

    @Test
    void runsOfAllDagsNewestFirstWithDuration() {
        answer("GET /api/v2/dags/~/dagRuns?limit=20&order_by=-run_after&state=failed", 200, """
                {"dag_runs":[{"dag_id":"lakehouse_demo","dag_run_id":"manual__2026-12-08T10:00:00+00:00","state":"failed",
                  "run_type":"manual","start_date":"2026-12-08T10:00:00Z","end_date":"2026-12-08T10:01:30Z","conf":{"rows":"100"}}],
                 "total_entries":3}""");
        var rows = op("runs").read(new ConnectorCall(target(), Map.of("state", "failed"), 20));
        assertTrue(rows.hasMore());
        var r = rows.rows().get(0);
        assertEquals(90.0, r.get("seconds"));
        assertEquals("{\"rows\":\"100\"}", r.get("conf"));
    }

    @Test
    void tasksCarryTheirWorkerPod() {
        answer("GET /api/v2/dags/lakehouse_demo/dagRuns/manual__1/taskInstances?limit=100", 200, """
                {"task_instances":[{"task_id":"train_model","state":"running","try_number":1,"start_date":"2026-12-08T10:01:00Z",
                  "end_date":null,"hostname":"lakehouse-demo-train-model-x1","operator":"KubernetesPodOperator"}],"total_entries":1}""");
        var t = op("tasks").read(new ConnectorCall(target(), Map.of("dag", "lakehouse_demo", "run", "manual__1"), 100)).rows().get(0);
        assertEquals("lakehouse-demo-train-model-x1", t.get("pod"));
        assertNull(t.get("seconds"));
    }

    @Test
    void aRunIdWhosePlusBecameASpaceStillFindsTheRun() {
        answer("GET /api/v2/dags/d/dagRuns/manual__2026-12-08T15%3A39%3A16%2B00%3A00/taskInstances?limit=10", 200,
                "{\"task_instances\":[],\"total_entries\":0}");
        var rows = op("tasks").read(new ConnectorCall(target(), Map.of("dag", "d", "run", "manual__2026-12-08T15:39:16 00:00"), 10));
        assertTrue(rows.rows().isEmpty());
    }

    @Test
    void triggerSendsConfAndNote() {
        answer("POST /api/v2/dags/lakehouse_demo/dagRuns", 200, "{\"dag_run_id\":\"manual__2\",\"state\":\"queued\"}");
        var out = op("trigger").write(new ConnectorCall(target(), Map.of("dag", "lakehouse_demo", "conf", "{\"rows\":\"100\"}", "note", "from Capisco"), 1));
        assertEquals("manual__2", out.get("run"));
        assertEquals("{\"logical_date\":null,\"conf\":{\"rows\":\"100\"},\"note\":\"from Capisco\"}", bodies.get(0));
    }

    @Test
    void refusesBadInputAndReportsUpstreamErrors() {
        assertEquals("invalidParams", assertThrows(ConnectorException.class,
                () -> op("trigger").write(new ConnectorCall(target(), Map.of("dag", "x y"), 1))).code());
        assertEquals("invalidParams", assertThrows(ConnectorException.class,
                () -> op("trigger").write(new ConnectorCall(target(), Map.of("dag", "d", "conf", "[1]"), 1))).code());
        assertTrue(requests.isEmpty());
        assertEquals("notFound", assertThrows(ConnectorException.class,
                () -> op("tasks").read(new ConnectorCall(target(), Map.of("dag", "d", "run", "r"), 10))).code());
    }
}
