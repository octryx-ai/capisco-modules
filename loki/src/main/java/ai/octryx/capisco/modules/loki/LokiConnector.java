package ai.octryx.capisco.modules.loki;

import ai.octryx.capisco.moduleapi.ModuleTenantKeyKind;
import ai.octryx.capisco.moduleapi.connector.*;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryConnector;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryReader;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Loki, read only over its HTTP API, as a source of the log widgets, tenant-separated by {@link LokiTenants}. Its one
 * operation, {@code labels}, lists the stream labels and their values a builder can use as facets.
 */
public class LokiConnector implements Connector, TelemetryConnector {

    public static final String ID = "loki";
    static final List<String> DEFAULT_STREAM_LABELS = List.of("service_name", "detected_level", "host", "namespace", "job");

    private final LokiTenants tenants;
    private final String serviceLabel, severityLabel, hostLabel;
    private final List<String> streamLabels;

    /** Settings below {@code app.connectors.loki.}; see the README of this repository. */
    public LokiConnector(ConnectorHost host) {
        this(new LokiTenants("org-id".equals(host.setting(ID + ".tenant-mode").orElse("label").trim()) ? LokiTenants.Mode.ORG_ID : LokiTenants.Mode.LABEL,
                        host.setting(ID + ".tenant-label").map(String::trim).orElse("tenant"),
                        host.settingList(ID + ".org-ids").orElse(List.of()),
                        () -> host.tenantScope().visibleTenantKeys(ModuleTenantKeyKind.PLATFORM_ID)),
                host.setting(ID + ".service-label").map(String::trim).orElse("service_name"),
                host.setting(ID + ".severity-label").map(String::trim).orElse("detected_level"),
                host.setting(ID + ".host-label").map(String::trim).orElse("host"),
                host.settingList(ID + ".stream-labels").orElse(DEFAULT_STREAM_LABELS));
    }

    LokiConnector(LokiTenants tenants, String serviceLabel, String severityLabel, String hostLabel, List<String> streamLabels) {
        for (String l : List.of(serviceLabel, severityLabel, hostLabel)) {
            if (!LogQl.LABEL.matcher(l).matches()) throw new IllegalStateException("app.connectors.loki: invalid label name " + l);
        }
        this.tenants = tenants;
        this.serviceLabel = serviceLabel;
        this.severityLabel = severityLabel;
        this.hostLabel = hostLabel;
        this.streamLabels = streamLabels.stream().map(String::trim).filter(l -> LogQl.LABEL.matcher(l).matches()).toList();
    }

    @Override public String id() { return ID; }
    @Override public String label() { return "Loki (logs, read-only)"; }

    @Override
    public Set<AuthMode> authModes() {
        return Set.of(AuthMode.NONE, AuthMode.BEARER_FILE, AuthMode.BASIC_FILES, AuthMode.BEARER, AuthMode.BASIC);
    }

    @Override
    public List<FixedOperation> fixedOperations() {
        return List.of(new FixedOperation("labels", OperationKind.READ, "Stream labels and values"));
    }

    @Override
    public List<ConnectorOperation> operations(ConnectorTarget target) {
        return List.of(new Labels());
    }

    @Override
    public TelemetryReader telemetry(ConnectorTarget target) {
        return new LokiTelemetry(this, target);
    }

    LokiTenants tenants() { return tenants; }
    String serviceLabel() { return serviceLabel; }
    String severityLabel() { return severityLabel; }
    String hostLabel() { return hostLabel; }
    String tenantLabel() { return tenants.label(); }

    /** Widget fields that are stream labels (go into the selector); every other field filters after it. */
    List<String> streamFields() {
        var out = new ArrayList<String>();
        if (streamLabels.contains(serviceLabel)) out.add("service");
        if (streamLabels.contains(severityLabel)) out.add("severity");
        if (streamLabels.contains(hostLabel)) out.add("host");
        streamLabels.forEach(l -> out.add("resource." + l));
        return out;
    }

    /** GET with the tenant headers; answers the {@code data} of a successful answer. */
    Json get(ConnectorTarget target, String path, Map<String, String> headers) {
        ConnectorResponse r = headers.isEmpty() ? target.send("GET", path, null) : target.sendWithHeaders("GET", path, null, headers);
        int s = r.status();
        if (s == 401 || s == 403) throw new ConnectorException(ConnectorException.FORBIDDEN, "upstreamDenied", "Loki refused the login");
        if (s == 400) {
            String why = r.text();
            throw new ConnectorException(ConnectorException.BAD_REQUEST, "rejected", "Loki refused the query: "
                    + (why.length() > 300 ? why.substring(0, 300) + "…" : why));
        }
        if (s == 429 || s == 503 || s == 504) throw new ConnectorException(ConnectorException.SERVICE_UNAVAILABLE, "unavailable", "Loki is busy (" + s + ")");
        if (s < 200 || s > 299) throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unavailable", "Loki answered " + s);
        Json root;
        try {
            root = Json.parse(r.text());
        } catch (RuntimeException e) {
            throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "Loki answered unreadable JSON");
        }
        if (!"success".equals(root.path("status").asText())) {
            throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "Loki did not report success");
        }
        return root.path("data");
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** Stream labels and their values in the last hour, for the caller's tenants; the tenant label itself is left out. */
    private final class Labels implements ConnectorOperation {
        @Override public String id() { return "labels"; }
        @Override public OperationKind kind() { return OperationKind.READ; }
        @Override public String label() { return "Stream labels and values"; }
        @Override public String description() { return "The stream labels of the caller's logs and their values (last hour)."; }
        @Override public List<ConnectorParam> params() { return List.of(); }

        @Override
        public List<ConnectorColumn> columns() {
            return List.of(new ConnectorColumn("label", ColumnType.string, "Label"), new ConnectorColumn("value", ColumnType.string, "Value"));
        }

        @Override
        public ConnectorRows read(ConnectorCall call) {
            Set<String> visible = tenants.visible();
            String matcher = tenants.matcher(visible);
            String match = matcher == null ? "{" + serviceLabel + "=~\".+\"}" : "{" + matcher + "}";
            var rows = new ArrayList<Map<String, Object>>();
            for (String label : streamLabels) {
                if (label.equals(tenantLabel())) continue;
                Json values = get(call.target(), "/loki/api/v1/label/" + label + "/values?query=" + enc(match), tenants.headers(visible));
                for (Json v : values) {
                    if (rows.size() >= call.limit()) break;
                    rows.add(Map.of("label", label, "value", v.asText("")));
                }
            }
            return new ConnectorRows(List.copyOf(rows), false, "labels " + rows.size());
        }
    }
}
