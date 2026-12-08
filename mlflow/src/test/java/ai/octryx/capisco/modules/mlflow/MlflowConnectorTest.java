package ai.octryx.capisco.modules.mlflow;

import ai.octryx.capisco.moduleapi.connector.ConnectorCall;
import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.connector.ConnectorOperation;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MlflowConnectorTest extends StandIn {

    private final MlflowConnector mlflow = new MlflowConnector("auc", "/mlflow");
    private static final String RUN = "0123456789abcdef0123456789abcdef";

    private ConnectorOperation op(String id) {
        return mlflow.operations(target()).stream().filter(o -> o.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void runsOfAnExperimentByNameWithPrimaryMetricAndSummaries() {
        answer("GET /mlflow/api/2.0/mlflow/experiments/get-by-name?experiment_name=order-returns", 200,
                "{\"experiment\":{\"experiment_id\":\"7\"}}");
        answer("POST /mlflow/api/2.0/mlflow/runs/search", 200, """
                {"runs":[{"info":{"run_id":"%s","run_name":"brave-owl","status":"FINISHED","start_time":1000,"end_time":4500,"user_id":"airflow"},
                  "data":{"metrics":[{"key":"auc","value":0.657}],"params":[{"key":"rows","value":"15000"}],"tags":[]}}]}""".formatted(RUN));
        var row = op("runs").read(new ConnectorCall(target(), Map.of("experiment", "order-returns"), 50)).rows().get(0);
        assertEquals(0.657, row.get("primary"));
        assertEquals(3.5, row.get("seconds"));
        assertEquals("rows 15000", row.get("params"));
        assertTrue(bodies.get(1).contains("\"experiment_ids\":[\"7\"]"), bodies.get(1));
    }

    @Test
    void versionsCarryTheirAliasAndTheMetricsOfTheirRun() {
        answer("GET /mlflow/api/2.0/mlflow/registered-models/get?name=order-returns", 200,
                "{\"registered_model\":{\"aliases\":[{\"alias\":\"production\",\"version\":\"3\"}]}}");
        answer("GET /mlflow/api/2.0/mlflow/model-versions/search?filter=name%3D%27order-returns%27&max_results=11&order_by=version_number%20DESC", 200,
                "{\"model_versions\":[{\"version\":\"3\",\"run_id\":\"%s\",\"status\":\"READY\",\"description\":\"AUC 0.66\",\"creation_timestamp\":1000}]}".formatted(RUN));
        answer("GET /mlflow/api/2.0/mlflow/runs/get?run_id=" + RUN, 200, "{\"run\":{\"data\":{\"metrics\":[{\"key\":\"auc\",\"value\":0.66}]}}}");
        var v = op("versions").read(new ConnectorCall(target(), Map.of("model", "order-returns"), 10)).rows().get(0);
        assertEquals("production", v.get("aliases"));
        assertEquals(0.66, v.get("primary"));
    }

    @Test
    void promoteMovesTheAliasAndRefusesBadInput() {
        answer("POST /mlflow/api/2.0/mlflow/registered-models/alias", 200, "{}");
        var out = op("promote").write(new ConnectorCall(target(), Map.of("model", "order-returns", "version", "3"), 1));
        assertEquals("production", out.get("alias"));
        assertTrue(bodies.get(0).contains("\"alias\":\"production\""));
        assertEquals("invalidParams", assertThrows(ConnectorException.class,
                () -> op("promote").write(new ConnectorCall(target(), Map.of("model", "m", "version", "3; drop"), 1))).code());
        assertEquals("invalidParams", assertThrows(ConnectorException.class,
                () -> op("run-values").read(new ConnectorCall(target(), Map.of("run", "../x"), 10))).code());
    }

    @Test
    void artifactsOfARunAndNoPathOutsideIt() {
        answer("GET /mlflow/api/2.0/mlflow/artifacts/list?run_id=" + RUN, 200,
                "{\"files\":[{\"path\":\"model\",\"is_dir\":true},{\"path\":\"metrics.json\",\"is_dir\":false,\"file_size\":120}]}");
        var rows = op("artifacts").read(new ConnectorCall(target(), Map.of("run", RUN), 10)).rows();
        assertEquals(true, rows.get(0).get("folder"));
        assertEquals(120.0, rows.get(1).get("bytes"));
        assertThrows(ConnectorException.class, () -> op("artifacts").read(new ConnectorCall(target(), Map.of("run", RUN, "path", "../etc"), 10)));
    }

    @Test
    void aModelNamesItsTrainingPipeline() {
        answer("GET /mlflow/api/2.0/mlflow/registered-models/search?max_results=2&filter=name%3D%27order-returns%27", 200, """
                {"registered_models":[{"name":"order-returns","aliases":[{"alias":"production","version":"2"}],
                  "latest_versions":[{"version":"3"}],"tags":[{"key":"capisco.pipeline","value":"train_order_returns"}]}]}""");
        var row = op("models").read(new ConnectorCall(target(), Map.of("model", "order-returns"), 1)).rows().get(0);
        assertEquals("train_order_returns", row.get("pipeline"));
        assertEquals("order-returns", row.get("experiment"));
        assertEquals("2", row.get("productionVersion"));
        assertEquals("3", row.get("latestVersion"));
    }

    @Test
    void theReleaseRecordIsWrittenAsVersionTagsAndReadBack() {
        answer("POST /mlflow/api/2.0/mlflow/model-versions/set-tag", 200, "{}");
        var out = op("set-tags").write(new ConnectorCall(target(), Map.of("model", "order-returns", "version", "3",
                "tags", "{\"capisco.release.approved-by\":\"ana\",\"capisco.release.verification\":\"ok\"}"), 1));
        assertEquals(2, out.get("tags"));
        assertTrue(bodies.get(0).contains("\"key\":\"capisco.release.approved-by\""), bodies.get(0));
        assertEquals("invalidParams", assertThrows(ConnectorException.class, () -> op("set-tags").write(new ConnectorCall(target(),
                Map.of("model", "m", "version", "1", "tags", "{\"mlflow.user\":\"x\"}"), 1))).code());
        answer("GET /mlflow/api/2.0/mlflow/registered-models/get?name=order-returns", 200, "{\"registered_model\":{}}");
        answer("GET /mlflow/api/2.0/mlflow/model-versions/search?filter=name%3D%27order-returns%27&max_results=11&order_by=version_number%20DESC", 200,
                "{\"model_versions\":[{\"version\":\"3\",\"run_id\":\"\",\"tags\":[{\"key\":\"capisco.release.approved-by\",\"value\":\"ana\"}]}]}");
        assertEquals("ana", op("versions").read(new ConnectorCall(target(), Map.of("model", "order-returns"), 10)).rows().get(0).get("approvedBy"));
    }
}
