package ai.octryx.capisco.modules.kubernetes;

import ai.octryx.capisco.moduleapi.connector.ConnectorCall;
import ai.octryx.capisco.moduleapi.connector.ConnectorOperation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class KubernetesConnectorTest extends StandIn {

    private final KubernetesConnector cluster = new KubernetesConnector("capisco.octryx.ai/pool");

    @BeforeEach
    void cluster() {
        answer("GET /api/v1/nodes", 200, """
                {"items":[
                 {"metadata":{"name":"n1","creationTimestamp":"2026-12-01T00:00:00Z","labels":{"capisco.octryx.ai/pool":"notebooks",
                   "node.kubernetes.io/instance-type":"m7i.xlarge","karpenter.sh/capacity-type":"spot"}},
                  "status":{"allocatable":{"cpu":"3920m","memory":"15Gi"},"conditions":[{"type":"Ready","status":"True"}]}},
                 {"metadata":{"name":"n2","labels":{}},"status":{"allocatable":{"cpu":"2","memory":"8Gi"},
                  "conditions":[{"type":"Ready","status":"False"}]}}]}""");
        answer("GET /api/v1/pods?fieldSelector=status.phase%3DRunning", 200, """
                {"items":[{"spec":{"nodeName":"n1","containers":[{"resources":{"requests":{"cpu":"500m","memory":"1Gi"}}},
                                                                {"resources":{"requests":{"cpu":"1","memory":"512Mi"}}}]}},
                          {"spec":{"nodeName":"n2","containers":[{"resources":{}}]}}]}""");
    }

    private ConnectorOperation op(String id) {
        return cluster.operations(target()).stream().filter(o -> o.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void nodesShowWhatTheirPodsRequest() {
        var rows = op("nodes").read(new ConnectorCall(target(), Map.of(), 50)).rows();
        var n1 = rows.stream().filter(r -> r.get("node").equals("n1")).findFirst().orElseThrow();
        assertEquals("notebooks", n1.get("pool"));
        assertEquals(1.5, n1.get("cpuRequested"));
        assertEquals(3.92, n1.get("cpuAllocatable"));
        assertEquals(1.5, n1.get("memRequestedGi"));
        assertEquals("spot", n1.get("capacity"));
        assertEquals("system", rows.stream().filter(r -> r.get("node").equals("n2")).findFirst().orElseThrow().get("pool"));
    }

    @Test
    void poolsSumUpAndTakeTheKarpenterLimit() {
        answer("GET /apis/karpenter.sh/v1/nodepools", 200, """
                {"items":[{"metadata":{"name":"notebooks"},"spec":{"limits":{"cpu":"64","memory":"256Gi"}}},
                          {"metadata":{"name":"notebooks-gpu"},"spec":{"limits":{"cpu":"32"}}}]}""");
        var rows = op("pools").read(new ConnectorCall(target(), Map.of(), 50)).rows();
        var nb = rows.stream().filter(r -> r.get("pool").equals("notebooks")).findFirst().orElseThrow();
        assertEquals(64.0, nb.get("cpuLimit"));
        assertEquals(256.0, nb.get("memLimitGi"));
        assertEquals("Karpenter", nb.get("provisioner"));
        var gpu = rows.stream().filter(r -> r.get("pool").equals("notebooks-gpu")).findFirst().orElseThrow();
        assertEquals(0.0, gpu.get("nodes"));
        assertEquals("fixed", rows.stream().filter(r -> r.get("pool").equals("system")).findFirst().orElseThrow().get("provisioner"));
    }

    @Test
    void withoutKarpenterThePoolsAreTheNodeLabels() {
        answer("GET /apis/karpenter.sh/v1/nodepools", 404, "{}");
        assertEquals(2, op("pools").read(new ConnectorCall(target(), Map.of(), 50)).rows().size());
        assertEquals(0.25, KubernetesConnector.quantity("250m"));
        assertEquals(1073741824.0, KubernetesConnector.quantity("1Gi"));
    }
}
