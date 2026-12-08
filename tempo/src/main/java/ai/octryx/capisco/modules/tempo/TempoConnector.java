package ai.octryx.capisco.modules.tempo;

import ai.octryx.capisco.moduleapi.ModuleTenantKeyKind;
import ai.octryx.capisco.moduleapi.connector.*;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryConnector;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryReader;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Tempo, read only over its HTTP API, as a source of the trace widgets, tenant-separated by {@link TempoTenants}. Its
 * one operation, {@code services}, lists the services of the caller's traces.
 */
public class TempoConnector implements Connector, TelemetryConnector {

    public static final String ID = "tempo";

    private final TempoTenants tenants;

    /** Settings below {@code app.connectors.tempo.}; see the README of this repository. */
    public TempoConnector(ConnectorHost host) {
        this(new TempoTenants("org-id".equals(host.setting(ID + ".tenant-mode").orElse("attribute").trim())
                ? TempoTenants.Mode.ORG_ID : TempoTenants.Mode.ATTRIBUTE,
                host.setting(ID + ".tenant-attribute").map(String::trim).orElse("tenant.id"),
                host.settingList(ID + ".org-ids").orElse(List.of()),
                () -> host.tenantScope().visibleTenantKeys(ModuleTenantKeyKind.PLATFORM_ID)));
    }

    TempoConnector(TempoTenants tenants) {
        this.tenants = tenants;
    }

    @Override public String id() { return ID; }
    @Override public String label() { return "Tempo (traces, read-only)"; }

    @Override
    public Set<AuthMode> authModes() {
        return Set.of(AuthMode.NONE, AuthMode.BEARER_FILE, AuthMode.BASIC_FILES, AuthMode.BEARER, AuthMode.BASIC);
    }

    @Override
    public List<FixedOperation> fixedOperations() {
        return List.of(new FixedOperation("services", OperationKind.READ, "Services"));
    }

    @Override
    public List<ConnectorOperation> operations(ConnectorTarget target) {
        return List.of(new Services());
    }

    @Override
    public TelemetryReader telemetry(ConnectorTarget target) {
        return new TempoTelemetry(this, target);
    }

    TempoTenants tenants() {
        return tenants;
    }

    /** GET with the tenant headers; the parsed answer, or null for a 404 when {@code notFoundIsEmpty}. */
    Json get(ConnectorTarget target, String path, Map<String, String> headers, boolean notFoundIsEmpty) {
        ConnectorResponse r = headers.isEmpty() ? target.send("GET", path, null) : target.sendWithHeaders("GET", path, null, headers);
        int s = r.status();
        if (s == 404 && notFoundIsEmpty) return null;
        if (s == 401 || s == 403) throw new ConnectorException(ConnectorException.FORBIDDEN, "upstreamDenied", "Tempo refused the login");
        if (s == 400) {
            String why = r.text();
            throw new ConnectorException(ConnectorException.BAD_REQUEST, "rejected", "Tempo refused the query: "
                    + (why.length() > 300 ? why.substring(0, 300) + "…" : why));
        }
        if (s == 429 || s == 503 || s == 504) throw new ConnectorException(ConnectorException.SERVICE_UNAVAILABLE, "unavailable", "Tempo is busy (" + s + ")");
        if (s < 200 || s > 299) throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unavailable", "Tempo answered " + s);
        try {
            return Json.parse(r.text());
        } catch (RuntimeException e) {
            throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "Tempo answered unreadable JSON");
        }
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** The service names of the caller's traces (tag values of resource.service.name). */
    private final class Services implements ConnectorOperation {
        @Override public String id() { return "services"; }
        @Override public OperationKind kind() { return OperationKind.READ; }
        @Override public String label() { return "Services"; }
        @Override public String description() { return "The services of the caller's traces."; }
        @Override public List<ConnectorParam> params() { return List.of(); }
        @Override public List<ConnectorColumn> columns() { return List.of(new ConnectorColumn("service", ColumnType.string, "Service")); }

        @Override
        public ConnectorRows read(ConnectorCall call) {
            Set<String> visible = tenants.visible();
            String condition = tenants.condition(visible);
            String q = condition == null ? "" : "?q=" + enc("{ " + condition + " }");
            Json answer = get(call.target(), "/api/v2/search/tag/resource.service.name/values" + q, tenants.headers(visible), false);
            var rows = new ArrayList<Map<String, Object>>();
            for (Json v : answer.path("tagValues")) {
                if (rows.size() >= call.limit()) break;
                rows.add(Map.of("service", v.path("value").asText(v.asText(""))));
            }
            return new ConnectorRows(List.copyOf(rows), false, "services " + rows.size());
        }
    }
}
