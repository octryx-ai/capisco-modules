package ai.octryx.capisco.modules.kubernetes;

import ai.octryx.capisco.moduleapi.connector.*;

import java.util.*;

import static ai.octryx.capisco.modules.kubernetes.KubernetesConnector.*;

/**
 * Per node pool: nodes, requested against allocatable CPU and memory, and the pool's limit - from the Karpenter
 * NodePool of the same name when Karpenter is installed (spec.limits); pools without one show no limit.
 */
final class Pools implements ConnectorOperation {

    private final KubernetesConnector k;

    Pools(KubernetesConnector k) {
        this.k = k;
    }

    @Override public String id() { return "pools"; }
    @Override public OperationKind kind() { return OperationKind.READ; }
    @Override public String label() { return "Node pools"; }
    @Override public List<ConnectorParam> params() { return List.of(); }

    @Override
    public List<ConnectorColumn> columns() {
        return List.of(c("pool", ColumnType.string, "Pool"), c("nodes", ColumnType.number, "Nodes"),
                c("ready", ColumnType.number, "Ready"), c("cpuRequested", ColumnType.number, "CPU requested"),
                c("cpuAllocatable", ColumnType.number, "CPU allocatable"), c("cpuLimit", ColumnType.number, "CPU limit"),
                c("memRequestedGi", ColumnType.number, "Memory requested (GiB)"),
                c("memAllocatableGi", ColumnType.number, "Memory allocatable (GiB)"),
                c("memLimitGi", ColumnType.number, "Memory limit (GiB)"), c("cpuUsedPct", ColumnType.number, "CPU requested (%)"),
                c("provisioner", ColumnType.string, "Provisioned by"));
    }

    @Override
    public ConnectorRows read(ConnectorCall call) {
        Map<String, double[]> requested = k.requests(call.target());
        var pools = new TreeMap<String, double[]>();  // nodes, ready, cpuReq, cpuAlloc, memReq, memAlloc
        for (Json n : k.get(call.target(), "/api/v1/nodes", false).path("items")) {
            Map<String, Object> node = Nodes.row(k, n, requested);
            double[] p = pools.computeIfAbsent((String) node.get("pool"), x -> new double[6]);
            p[0]++;
            if (Boolean.TRUE.equals(node.get("ready"))) p[1]++;
            p[2] += (double) node.get("cpuRequested");
            p[3] += (double) node.get("cpuAllocatable");
            p[4] += (double) node.get("memRequestedGi");
            p[5] += (double) node.get("memAllocatableGi");
        }
        // Karpenter NodePools: their limits, and pools that have no node right now (scaled to zero)
        var limits = new HashMap<String, double[]>();
        Json nodePools = k.get(call.target(), "/apis/karpenter.sh/v1/nodepools", true);
        if (nodePools != null) {
            for (Json np : nodePools.path("items")) {
                String name = np.path("metadata").path("name").asText("");
                Json lim = np.path("spec").path("limits");
                limits.put(name, new double[]{quantity(lim.path("cpu").asText("")), quantity(lim.path("memory").asText(""))});
                pools.computeIfAbsent(name, x -> new double[6]);
            }
        }
        var rows = new ArrayList<Map<String, Object>>();
        pools.forEach((pool, p) -> {
            double[] lim = limits.get(pool);
            var row = new LinkedHashMap<String, Object>();
            row.put("pool", pool);
            row.put("nodes", p[0]);
            row.put("ready", p[1]);
            row.put("cpuRequested", round(p[2], 2));
            row.put("cpuAllocatable", round(p[3], 2));
            row.put("cpuLimit", lim == null || lim[0] == 0 ? null : round(lim[0], 2));
            row.put("memRequestedGi", round(p[4], 2));
            row.put("memAllocatableGi", round(p[5], 2));
            row.put("memLimitGi", lim == null || lim[1] == 0 ? null : round(lim[1] / 1073741824.0, 2));
            row.put("cpuUsedPct", p[3] > 0 ? round(100 * p[2] / p[3], 1) : null);
            row.put("provisioner", lim != null ? "Karpenter" : "fixed");
            rows.add(row);
        });
        return KubernetesConnector.rows(rows, call.limit(), "Kubernetes node pools");
    }
}
