package ai.octryx.capisco.modules.kubernetes;

import ai.octryx.capisco.moduleapi.connector.*;

import java.util.*;

import static ai.octryx.capisco.modules.kubernetes.KubernetesConnector.*;

/** Every node: pool, instance type, spot or on demand, ready, age, and requested against allocatable CPU and memory. */
final class Nodes implements ConnectorOperation {

    private final KubernetesConnector k;

    Nodes(KubernetesConnector k) {
        this.k = k;
    }

    @Override public String id() { return "nodes"; }
    @Override public OperationKind kind() { return OperationKind.READ; }
    @Override public String label() { return "Nodes"; }
    @Override public List<ConnectorParam> params() { return List.of(); }

    @Override
    public List<ConnectorColumn> columns() {
        return List.of(c("node", ColumnType.string, "Node"), c("pool", ColumnType.string, "Pool"),
                c("instance", ColumnType.string, "Instance type"), c("capacity", ColumnType.string, "Capacity type"),
                c("zone", ColumnType.string, "Zone"), c("ready", ColumnType.bool, "Ready"), c("age", ColumnType.string, "Age"),
                c("cpuRequested", ColumnType.number, "CPU requested"), c("cpuAllocatable", ColumnType.number, "CPU allocatable"),
                c("memRequestedGi", ColumnType.number, "Memory requested (GiB)"),
                c("memAllocatableGi", ColumnType.number, "Memory allocatable (GiB)"),
                c("cpuUsedPct", ColumnType.number, "CPU requested (%)"), c("created", ColumnType.timestamp, "Created"));
    }

    @Override
    public ConnectorRows read(ConnectorCall call) {
        Map<String, double[]> requested = k.requests(call.target());
        var rows = new ArrayList<Map<String, Object>>();
        for (Json n : k.get(call.target(), "/api/v1/nodes", false).path("items")) rows.add(row(k, n, requested));
        rows.sort(Comparator.comparing((Map<String, Object> r) -> String.valueOf(r.get("pool")))
                .thenComparing(r -> String.valueOf(r.get("node"))));
        return KubernetesConnector.rows(rows, call.limit(), "Kubernetes nodes");
    }

    static Map<String, Object> row(KubernetesConnector k, Json n, Map<String, double[]> requested) {
        Json meta = n.path("metadata"), labels = meta.path("labels");
        String name = meta.path("name").asText("");
        double[] req = requested.getOrDefault(name, new double[2]);
        double cpu = quantity(n.path("status").path("allocatable").path("cpu").asText(""));
        double mem = quantity(n.path("status").path("allocatable").path("memory").asText(""));
        boolean ready = false;
        for (Json cond : n.path("status").path("conditions")) {
            if ("Ready".equals(cond.path("type").asText(""))) ready = "True".equals(cond.path("status").asText(""));
        }
        var row = new LinkedHashMap<String, Object>();
        row.put("node", name);
        String pool = labels.path(k.poolLabel).asText("");
        row.put("pool", pool.isEmpty() ? "system" : pool);
        row.put("instance", labels.path("node.kubernetes.io/instance-type").asText(""));
        row.put("capacity", labels.path("karpenter.sh/capacity-type").asText(""));
        row.put("zone", labels.path("topology.kubernetes.io/zone").asText(""));
        row.put("ready", ready);
        row.put("age", age(meta.path("creationTimestamp").asText("")));
        row.put("cpuRequested", round(req[0], 2));
        row.put("cpuAllocatable", round(cpu, 2));
        row.put("memRequestedGi", round(req[1] / 1073741824.0, 2));
        row.put("memAllocatableGi", round(mem / 1073741824.0, 2));
        row.put("cpuUsedPct", cpu > 0 ? round(100 * req[0] / cpu, 1) : null);
        row.put("created", meta.path("creationTimestamp").asText(null));
        return row;
    }
}
