package ai.octryx.capisco.modules.iceberg;

import ai.octryx.capisco.moduleapi.connector.ConnectorCall;
import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.connector.ConnectorOperation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class IcebergConnectorTest extends StandIn {

    private final IcebergConnector catalog = new IcebergConnector("lakehouse");
    private static final String META = """
            {"metadata":{"format-version":2,"location":"s3://b/warehouse/orders","last-updated-ms":1765180800000,
             "current-schema-id":0,"schemas":[{"schema-id":0,"fields":[
               {"id":1,"name":"order_id","required":true,"type":"string","doc":"Order number"},
               {"id":2,"name":"email","required":false,"type":"string"}]}],
             "current-snapshot-id":2,"snapshots":[
               {"snapshot-id":1,"timestamp-ms":1765100000000,"summary":{"operation":"append","added-records":"100","total-records":"100"}},
               {"snapshot-id":2,"timestamp-ms":1765180800000,"summary":{"operation":"append","added-records":"50","total-records":"150",
                "total-files-size":"4096","total-data-files":"2"}}],
             "properties":{"comment":"Orders of the shop","owner":"sales","capisco.layer":"clean","capisco.pii-columns":"email",
               "capisco.checks":"[{\\"name\\":\\"ids\\",\\"sql\\":\\"countIf(order_id IS NULL) = 0\\"}]",
               "capisco.freshness-hours":"24"}}}""";

    @BeforeEach
    void catalogConfig() {
        answer("GET /catalog/v1/config?warehouse=lakehouse", 200, "{\"defaults\":{\"prefix\":\"w-1\"}}");
    }

    private ConnectorOperation op(String id) {
        return catalog.operations(target()).stream().filter(o -> o.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void tablesOfEveryNamespaceWithWhatDescribesThem() {
        answer("GET /catalog/v1/w-1/namespaces", 200, "{\"namespaces\":[[\"demo\"]]}");
        answer("GET /catalog/v1/w-1/namespaces/demo/tables", 200, "{\"identifiers\":[{\"namespace\":[\"demo\"],\"name\":\"orders\"}]}");
        answer("GET /catalog/v1/w-1/namespaces/demo/tables/orders", 200, META);
        var row = op("tables").read(new ConnectorCall(target(), Map.of(), 50)).rows().get(0);
        assertEquals("demo.orders", row.get("table"));
        assertEquals("Orders of the shop", row.get("description"));
        assertEquals("clean", row.get("layer"));
        assertEquals(true, row.get("pii"));
        assertEquals(150.0, row.get("rows"));
        assertEquals(1.0, row.get("checks"));
        assertEquals(2.0, row.get("snapshots"));
        assertEquals(24.0, row.get("expectedHours"));
        assertEquals("late", row.get("freshness"));  // last change long ago in the fixture
    }

    @Test
    void columnsMarkPersonalDataAndSnapshotsTheCurrentOne() {
        answer("GET /catalog/v1/w-1/namespaces/demo/tables/orders", 200, META);
        var cols = op("columns").read(new ConnectorCall(target(), Map.of("table", "demo.orders"), 50)).rows();
        assertEquals("Order number", cols.get(0).get("description"));
        assertEquals(false, cols.get(0).get("pii"));
        assertEquals(true, cols.get(1).get("pii"));
        var snaps = op("snapshots").read(new ConnectorCall(target(), Map.of("table", "demo.orders"), 50)).rows();
        assertEquals("2", snaps.get(0).get("snapshot"));
        assertEquals(true, snaps.get(0).get("current"));
        assertEquals(50.0, snaps.get(0).get("addedRows"));
    }

    @Test
    void describingSetsOnlyTheGivenPropertiesAndRefusesBadChecks() {
        answer("POST /catalog/v1/w-1/namespaces/demo/tables/orders", 200, META);
        var out = op("describe").write(new ConnectorCall(target(), Map.of("table", "demo.orders", "owner", "sales", "layer", "product"), 1));
        assertEquals("owner, capisco.layer", out.get("changed"));
        assertTrue(bodies.get(1).contains("\"action\":\"set-properties\""), bodies.get(1));
        assertFalse(bodies.get(1).contains("comment"), bodies.get(1));
        op("describe").write(new ConnectorCall(target(), Map.of("table", "demo.orders", "piiColumns", "-"), 1));
        assertTrue(bodies.get(2).contains("\"capisco.pii-columns\":\"\""), bodies.get(2));
        assertEquals("invalidParams", assertThrows(ConnectorException.class, () -> op("describe").write(
                new ConnectorCall(target(), Map.of("table", "demo.orders", "checks", "[{\"name\":\"x\",\"sql\":\"1; DROP\"}]"), 1))).code());
        assertEquals("invalidParams", assertThrows(ConnectorException.class, () -> op("describe").write(
                new ConnectorCall(target(), Map.of("table", "demo.orders", "layer", "gold"), 1))).code());
        assertEquals("invalidParams", assertThrows(ConnectorException.class, () -> op("describe").write(
                new ConnectorCall(target(), Map.of("table", "demo.orders", "checks", "[{\"name\":\"n\",\"sql\":\"1\",\"measure\":\"count()\"}]"), 1))).code());
        op("describe").write(new ConnectorCall(target(), Map.of("table", "demo.orders", "freshnessHours", "6",
                "checks", "[{\"name\":\"rows\",\"measure\":\"count()\",\"min\":1,\"severity\":\"warning\"}]"), 1));
        assertThrows(ConnectorException.class, () -> op("columns").read(new ConnectorCall(target(), Map.of("table", "../x"), 1)));
    }
}
