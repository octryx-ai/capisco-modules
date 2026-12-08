package ai.octryx.capisco.modules.search;

import ai.octryx.capisco.moduleapi.ModuleTenantKeyKind;
import ai.octryx.capisco.moduleapi.connector.*;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryConnector;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryReader;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Elasticsearch or OpenSearch, read only over the search API, as a source of the log widgets. Every search carries a
 * terms filter on the tenant field; hits of other tenants are dropped. Its one operation, {@code indices}, lists the
 * indices of the configured pattern with their document counts.
 */
public class SearchConnector implements Connector, TelemetryConnector {

    public static final String ID = "search";
    static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

    private final SearchFields fields;
    private final Supplier<Optional<Set<String>>> scope;

    /** Settings below {@code app.connectors.search.}; see the README of this repository. */
    public SearchConnector(ConnectorHost host) {
        this(fields(host), () -> host.tenantScope().visibleTenantKeys(ModuleTenantKeyKind.PLATFORM_ID));
    }

    SearchConnector(SearchFields fields, Supplier<Optional<Set<String>>> scope) {
        this.fields = fields;
        this.scope = scope;
    }

    private static SearchFields fields(ConnectorHost host) {
        SearchFields d = SearchFields.ecs(host.setting(ID + ".index").map(String::trim).orElse("logs-*"));
        java.util.function.BiFunction<String, String, String> s = (name, fallback) -> host.setting(ID + ".field." + name).map(String::trim).orElse(fallback);
        return new SearchFields(d.index(), s.apply("time", d.time()), s.apply("body", d.body()), s.apply("severity", d.severity()),
                s.apply("service", d.service()), s.apply("host", d.host()), s.apply("trace-id", d.traceId()), s.apply("span-id", d.spanId()),
                s.apply("tenant", d.tenant()), host.setting(ID + ".attribute-prefix").orElse(d.attributePrefix()),
                host.setting(ID + ".resource-prefix").orElse(d.resourcePrefix()));
    }

    @Override public String id() { return ID; }
    @Override public String label() { return "Elasticsearch / OpenSearch (logs, read-only)"; }

    @Override
    public Set<AuthMode> authModes() {
        return Set.of(AuthMode.NONE, AuthMode.BEARER_FILE, AuthMode.BASIC_FILES, AuthMode.BEARER, AuthMode.BASIC, AuthMode.HEADER_FILE, AuthMode.HEADER);
    }

    @Override
    public List<FixedOperation> fixedOperations() {
        return List.of(new FixedOperation("indices", OperationKind.READ, "Indices and document counts"));
    }

    @Override
    public List<ConnectorOperation> operations(ConnectorTarget target) {
        return List.of(new Indices());
    }

    @Override
    public TelemetryReader telemetry(ConnectorTarget target) {
        return new SearchTelemetry(this, target);
    }

    SearchFields fields() {
        return fields;
    }

    /** One read's tenants: null = every tenant; refuses a caller without a usable tenant. */
    Set<String> visible() {
        Optional<Set<String>> keys;
        try {
            keys = scope.get();
        } catch (RuntimeException e) {
            throw noTenant();
        }
        if (keys == null) throw noTenant();
        if (keys.isEmpty()) return null;
        var safe = new TreeSet<String>();
        for (String k : keys.get()) if (k != null && KEY.matcher(k).matches()) safe.add(k);
        if (safe.isEmpty()) throw noTenant();
        return safe;
    }

    /** POST a search to the index pattern; the parsed answer. */
    Json search(ConnectorTarget target, Map<String, Object> body) {
        ConnectorResponse r = target.send("POST", "/" + fields.index() + "/_search?ignore_unavailable=true",
                JsonOut.write(body).getBytes(StandardCharsets.UTF_8));
        return answer(r);
    }

    static Json answer(ConnectorResponse r) {
        int s = r.status();
        if (s == 401 || s == 403) throw new ConnectorException(ConnectorException.FORBIDDEN, "upstreamDenied", "The search store refused the login");
        if (s == 400) {
            String why = r.text();
            throw new ConnectorException(ConnectorException.BAD_REQUEST, "rejected", "The search store refused the query: "
                    + (why.length() > 300 ? why.substring(0, 300) + "…" : why));
        }
        if (s == 429 || s == 503 || s == 504) throw new ConnectorException(ConnectorException.SERVICE_UNAVAILABLE, "unavailable", "The search store is busy (" + s + ")");
        if (s < 200 || s > 299) throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unavailable", "The search store answered " + s);
        try {
            return Json.parse(r.text());
        } catch (RuntimeException e) {
            throw new ConnectorException(ConnectorException.BAD_GATEWAY, "unexpectedAnswer", "The search store answered unreadable JSON");
        }
    }

    static ConnectorException noTenant() {
        return new ConnectorException(ConnectorException.FORBIDDEN, "noTenant", "No tenant assigned - no logs are visible");
    }

    /** The indices of the pattern with their document counts (administrators and builders). */
    private final class Indices implements ConnectorOperation {
        @Override public String id() { return "indices"; }
        @Override public OperationKind kind() { return OperationKind.READ; }
        @Override public String label() { return "Indices and document counts"; }
        @Override public String description() { return "The indices of the configured pattern; readers of one tenant get nothing."; }
        @Override public List<ConnectorParam> params() { return List.of(); }

        @Override
        public List<ConnectorColumn> columns() {
            return List.of(new ConnectorColumn("index", ColumnType.string, "Index"), new ConnectorColumn("docs", ColumnType.number, "Documents"));
        }

        @Override
        public ConnectorRows read(ConnectorCall call) {
            if (visible() != null) throw new ConnectorException(ConnectorException.FORBIDDEN, "denied", "Index lists are for readers of every tenant");
            Json list = answer(call.target().send("GET", "/_cat/indices/" + fields.index() + "?format=json&h=index,docs.count", null));
            var rows = new ArrayList<Map<String, Object>>();
            for (Json i : list) {
                if (rows.size() >= call.limit()) break;
                rows.add(Map.of("index", i.path("index").asText(""), "docs", Long.parseLong(i.path("docs.count").asText("0"))));
            }
            return new ConnectorRows(List.copyOf(rows), false, "indices " + rows.size());
        }
    }
}
