package ai.octryx.capisco.modules.kubernetes;

import ai.octryx.capisco.moduleapi.connector.*;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * A Kubernetes cluster, read only: its nodes with pool, instance and what the running pods request against what the
 * node offers, and per node pool the same summed up with the pool's limit (Karpenter NodePools when installed).
 * Setting below {@code app.connectors.kubernetes.}: {@code pool-label} (default {@code capisco.octryx.ai/pool}), the
 * node label that names a node's pool; nodes without it count as {@code system}.
 */
public class KubernetesConnector implements Connector {

    public static final String ID = "kubernetes";
    final String poolLabel;

    public KubernetesConnector(ConnectorHost host) {
        this(host.setting(ID + ".pool-label").orElse("capisco.octryx.ai/pool").trim());
    }

    KubernetesConnector(String poolLabel) {
        if (!poolLabel.matches("[A-Za-z0-9./_-]{1,120}")) throw new IllegalStateException("app.connectors.kubernetes.pool-label: not a label");
        this.poolLabel = poolLabel;
    }

    @Override public String id() { return ID; }
    @Override public String label() { return "Kubernetes (nodes and pools, read only)"; }
    @Override public Set<AuthMode> authModes() { return Set.of(AuthMode.BEARER_FILE, AuthMode.BEARER); }

    @Override
    public List<FixedOperation> fixedOperations() {
        return operations(null).stream().map(o -> new FixedOperation(o.id(), o.kind(), o.label())).toList();
    }

    @Override
    public List<ConnectorOperation> operations(ConnectorTarget target) {
        return List.of(new Nodes(this), new Pools(this));
    }

    Json get(ConnectorTarget target, String path, boolean optional) {
        ConnectorResponse r = target.send("GET", path, null);
        int s = r.status();
        if (optional && (s == 404 || s == 403)) return null;
        if (s == 401 || s == 403) throw new ConnectorException(ConnectorException.FORBIDDEN, "upstreamDenied", "The cluster refused to show " + path);
        if (s < 200 || s > 299) throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unavailable", "The cluster answered " + s);
        try {
            return Json.parse(r.text());
        } catch (RuntimeException e) {
            throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "The cluster answered unreadable JSON");
        }
    }

    /** CPU in cores ("250m", "2", "1500u") or memory in bytes ("512Mi", "8Gi", "1G", "1024"). */
    static double quantity(String q) {
        if (q == null || q.isBlank()) return 0;
        q = q.strip();
        String[][] units = {{"Ki", "1024"}, {"Mi", "1048576"}, {"Gi", "1073741824"}, {"Ti", "1099511627776"},
                {"n", "1e-9"}, {"u", "1e-6"}, {"m", "1e-3"}, {"k", "1e3"}, {"K", "1e3"}, {"M", "1e6"}, {"G", "1e9"}, {"T", "1e12"}};
        for (String[] u : units) {
            if (q.endsWith(u[0])) {
                try {
                    return Double.parseDouble(q.substring(0, q.length() - u[0].length())) * Double.parseDouble(u[1]);
                } catch (NumberFormatException e) {
                    return 0;
                }
            }
        }
        try {
            return Double.parseDouble(q);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Per node name: [cpu, memory] the running pods request. */
    Map<String, double[]> requests(ConnectorTarget target) {
        var out = new HashMap<String, double[]>();
        Json pods = get(target, "/api/v1/pods?fieldSelector=" + enc("status.phase=Running"), false);
        for (Json pod : pods.path("items")) {
            String node = pod.path("spec").path("nodeName").asText("");
            double[] sum = out.computeIfAbsent(node, k -> new double[2]);
            for (Json c : pod.path("spec").path("containers")) {
                sum[0] += quantity(c.path("resources").path("requests").path("cpu").asText(""));
                sum[1] += quantity(c.path("resources").path("requests").path("memory").asText(""));
            }
        }
        return out;
    }

    static String enc(String s) {
        return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    static double round(double v, int digits) {
        double f = Math.pow(10, digits);
        return Math.round(v * f) / f;
    }

    static String age(String created) {
        try {
            Duration d = Duration.between(Instant.parse(created), Instant.now());
            return d.toDays() > 0 ? d.toDays() + " d" : d.toHours() > 0 ? d.toHours() + " h" : d.toMinutes() + " min";
        } catch (RuntimeException e) {
            return "";
        }
    }

    static ConnectorColumn c(String name, ColumnType type, String label) {
        return new ConnectorColumn(name, type, label);
    }

    static ConnectorRows rows(List<Map<String, Object>> rows, int limit, String what) {
        boolean more = rows.size() > limit;
        return new ConnectorRows(more ? new ArrayList<>(rows.subList(0, limit)) : rows, more, what);
    }
}
