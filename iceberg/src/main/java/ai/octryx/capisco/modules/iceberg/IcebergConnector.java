package ai.octryx.capisco.modules.iceberg;

import ai.octryx.capisco.moduleapi.connector.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * An Iceberg REST catalog (Lakekeeper, Polaris, ...) as a data catalog: its tables with description, owner, layer,
 * personal data and quality checks (table properties), their columns and snapshots, and describing a table. Setting
 * below {@code app.connectors.iceberg.}: {@code warehouse} (default {@code lakehouse}), the warehouse to read.
 */
public class IcebergConnector implements Connector {

    public static final String ID = "iceberg";
    static final Pattern IDENT = Pattern.compile("[A-Za-z0-9_\\-]{1,120}");
    static final Pattern TABLE = Pattern.compile("[A-Za-z0-9_\\-]{1,120}\\.[A-Za-z0-9_\\-]{1,120}");
    /** The table properties this catalog reads and writes; {@code comment} and {@code owner} are Iceberg's own. */
    static final String DESCRIPTION = "comment", OWNER = "owner", LAYER = "capisco.layer", PII = "capisco.pii-columns",
            CHECKS = "capisco.checks", FRESHNESS = "capisco.freshness-hours";

    final String warehouse;
    private volatile String prefix;

    public IcebergConnector(ConnectorHost host) {
        this(host.setting(ID + ".warehouse").orElse("lakehouse").trim());
    }

    IcebergConnector(String warehouse) {
        if (!IDENT.matcher(warehouse).matches()) throw new IllegalStateException("app.connectors.iceberg.warehouse: not a name");
        this.warehouse = warehouse;
    }

    @Override public String id() { return ID; }
    @Override public String label() { return "Iceberg catalog (tables and their descriptions)"; }
    @Override public Set<AuthMode> authModes() { return Set.of(AuthMode.NONE, AuthMode.BEARER_FILE, AuthMode.BEARER); }

    @Override
    public List<FixedOperation> fixedOperations() {
        return operations(null).stream().map(o -> new FixedOperation(o.id(), o.kind(), o.label())).toList();
    }

    @Override
    public List<ConnectorOperation> operations(ConnectorTarget target) {
        return IcebergTables.operations(this);
    }

    /** One call below {@code /catalog/v1}; answers the parsed body. */
    Json call(ConnectorTarget target, String method, String path, Object body) {
        byte[] bytes = body == null ? null : JsonOut.write(body).getBytes(StandardCharsets.UTF_8);
        ConnectorResponse r = target.send(method, "/catalog/v1" + path, bytes);
        int s = r.status();
        if (s == 401 || s == 403) throw new ConnectorException(ConnectorException.FORBIDDEN, "upstreamDenied", "The catalog refused the login");
        if (s == 404) throw new ConnectorException(ConnectorException.NOT_FOUND, "notFound", "The catalog does not know it");
        if (s == 400 || s == 409) throw new ConnectorException(ConnectorException.BAD_REQUEST, "rejected", "The catalog refused the change (" + s + ")");
        if (s == 429 || s == 503) throw new ConnectorException(ConnectorException.SERVICE_UNAVAILABLE, "unavailable", "The catalog is busy (" + s + ")");
        if (s < 200 || s > 299) throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unavailable", "The catalog answered " + s);
        try {
            String text = r.text().strip();
            return Json.parse(text.isEmpty() ? "{}" : text);
        } catch (RuntimeException e) {
            throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "The catalog answered unreadable JSON");
        }
    }

    /** The warehouse's path prefix, from the catalog's config (asked once). */
    String prefix(ConnectorTarget target) {
        String p = prefix;
        if (p == null) {
            Json config = call(target, "GET", "/config?warehouse=" + enc(warehouse), null);
            p = config.path("overrides").path("prefix").asText("");
            if (p.isEmpty()) p = config.path("defaults").path("prefix").asText("");
            if (p.isEmpty()) throw new ConnectorException(ConnectorException.BAD_GATEWAY, "noWarehouse", "The catalog has no warehouse " + warehouse);
            prefix = p;
        }
        return "/" + p;
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** namespace.table checked; answers [namespace, table]. */
    static String[] table(ConnectorCall call) {
        String v = call.params().getOrDefault("table", "").strip();
        if (!TABLE.matcher(v).matches()) throw ConnectorException.invalidParams("Not a table (namespace.table): " + v);
        return v.split("\\.", 2);
    }

    static String time(Json millis) {
        double v = millis.asDouble(0);
        return v <= 0 ? null : Instant.ofEpochMilli((long) v).toString();
    }

    static Double number(Json j) {
        return number(j.asText(""));
    }

    static Double number(String t) {
        try {
            return t.isEmpty() ? null : Double.valueOf(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static ConnectorParam p(String name, boolean required, String label, int max) {
        return new ConnectorParam(name, required, label, null, max);
    }

    static ConnectorColumn c(String name, ColumnType type, String label) {
        return new ConnectorColumn(name, type, label);
    }

    static ConnectorOperation read(String id, String label, List<ConnectorParam> params, List<ConnectorColumn> columns,
                                   Function<ConnectorCall, ConnectorRows> body) {
        return new ConnectorOperation() {
            @Override public String id() { return id; }
            @Override public OperationKind kind() { return OperationKind.READ; }
            @Override public String label() { return label; }
            @Override public List<ConnectorParam> params() { return params; }
            @Override public List<ConnectorColumn> columns() { return columns; }
            @Override public ConnectorRows read(ConnectorCall call) { return body.apply(call); }
        };
    }

    static ConnectorRows rows(List<Map<String, Object>> rows, int limit, String what) {
        boolean more = rows.size() > limit;
        return new ConnectorRows(more ? new ArrayList<>(rows.subList(0, limit)) : rows, more, what);
    }
}
