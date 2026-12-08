package ai.octryx.capisco.modules.iceberg;

import ai.octryx.capisco.moduleapi.connector.*;

import java.util.*;

import static ai.octryx.capisco.modules.iceberg.IcebergConnector.*;

/** The tables of the warehouse with what describes them, one table's columns and snapshots, and describing a table. */
final class IcebergTables {

    private IcebergTables() {}

    private static final List<ConnectorColumn> TABLE_COLUMNS = List.of(
            c("table", ColumnType.string, "Table"), c("namespace", ColumnType.string, "Namespace"),
            c("name", ColumnType.string, "Name"), c("description", ColumnType.string, "Description"),
            c("owner", ColumnType.string, "Owner"), c("layer", ColumnType.string, "Layer"),
            c("pii", ColumnType.bool, "Personal data"), c("piiColumns", ColumnType.string, "Columns with personal data"),
            c("rows", ColumnType.number, "Rows"), c("bytes", ColumnType.number, "Size (bytes)"),
            c("files", ColumnType.number, "Files"), c("columns", ColumnType.number, "Columns"),
            c("snapshots", ColumnType.number, "Snapshots"), c("checks", ColumnType.number, "Quality checks"),
            c("checksJson", ColumnType.string, "Quality checks (JSON)"), c("updated", ColumnType.timestamp, "Last change"),
            c("location", ColumnType.string, "Location"), c("format", ColumnType.number, "Format version"),
            c("expectedHours", ColumnType.number, "Expected every (hours)"), c("freshness", ColumnType.string, "Freshness"),
            c("ageHours", ColumnType.number, "Hours since last change"));

    static List<ConnectorOperation> operations(IcebergConnector m) {
        return List.of(
                read("tables", "Tables of the catalog", List.of(p("namespace", false, "Only this namespace", 120),
                        new ConnectorParam("freshness", false, "Only fresh or late ones", List.of("fresh", "late"), 5)), TABLE_COLUMNS,
                        call -> tables(m, call)),
                read("table", "One table", List.of(p("table", true, "Table (namespace.table)", 250)), TABLE_COLUMNS,
                        call -> {
                            String[] t = IcebergConnector.table(call);
                            return new ConnectorRows(List.of(describe(t[0], t[1], load(m, call.target(), t[0], t[1]))), false, "An Iceberg table");
                        }),
                read("columns", "Columns of a table", List.of(p("table", true, "Table (namespace.table)", 250)), List.of(
                        c("position", ColumnType.number, "#"), c("column", ColumnType.string, "Column"),
                        c("type", ColumnType.string, "Type"), c("required", ColumnType.bool, "Required"),
                        c("pii", ColumnType.bool, "Personal data"), c("description", ColumnType.string, "Description")),
                        call -> columns(m, call)),
                read("snapshots", "Snapshots (versions) of a table", List.of(p("table", true, "Table (namespace.table)", 250)), List.of(
                        c("snapshot", ColumnType.string, "Snapshot"), c("time", ColumnType.timestamp, "Time"),
                        c("operation", ColumnType.string, "Operation"), c("addedRows", ColumnType.number, "Rows added"),
                        c("totalRows", ColumnType.number, "Rows"), c("addedFiles", ColumnType.number, "Files added"),
                        c("current", ColumnType.bool, "Current")),
                        call -> snapshots(m, call)),
                new Describe(m));
    }

    static Json load(IcebergConnector m, ConnectorTarget target, String namespace, String table) {
        return m.call(target, "GET", m.prefix(target) + "/namespaces/" + enc(namespace) + "/tables/" + enc(table), null).path("metadata");
    }

    private static Map<String, String> properties(Json meta) {
        var out = new TreeMap<String, String>();
        Json p = meta.path("properties");
        for (String k : p.keys()) out.put(k, p.path(k).asText(""));
        return out;
    }

    private static Json current(Json meta) {
        String id = meta.path("current-snapshot-id").asText("");
        for (Json s : meta.path("snapshots")) if (s.path("snapshot-id").asText("").equals(id)) return s;
        return Json.parse("{}");
    }

    private static Json schema(Json meta) {
        String id = meta.path("current-schema-id").asText("0");
        for (Json s : meta.path("schemas")) if (s.path("schema-id").asText("").equals(id)) return s;
        return meta.path("schema");
    }

    static Map<String, Object> describe(String namespace, String name, Json meta) {
        Map<String, String> props = properties(meta);
        Json summary = current(meta).path("summary");
        String pii = props.getOrDefault(PII, "").strip();
        int checks = 0;
        try {
            Json parsed = Json.parse(props.getOrDefault(CHECKS, "[]"));
            checks = parsed.isArray() ? parsed.size() : 0;
        } catch (RuntimeException e) {
            checks = 0;
        }
        var row = new LinkedHashMap<String, Object>();
        row.put("table", namespace + "." + name);
        row.put("namespace", namespace);
        row.put("name", name);
        row.put("description", props.getOrDefault(DESCRIPTION, ""));
        row.put("owner", props.getOrDefault(OWNER, ""));
        row.put("layer", props.getOrDefault(LAYER, ""));
        row.put("pii", !pii.isEmpty());
        row.put("piiColumns", pii);
        row.put("rows", number(summary.path("total-records")));
        row.put("bytes", number(summary.path("total-files-size")));
        row.put("files", number(summary.path("total-data-files")));
        row.put("columns", (double) schema(meta).path("fields").size());
        row.put("snapshots", (double) meta.path("snapshots").size());
        row.put("checks", (double) checks);
        row.put("checksJson", props.getOrDefault(CHECKS, ""));
        row.put("updated", time(meta.path("last-updated-ms")));
        row.put("location", meta.path("location").asText(""));
        row.put("format", number(meta.path("format-version")));
        // freshness: the last change against the interval the owner expects (property capisco.freshness-hours)
        Double expected = number(props.getOrDefault(FRESHNESS, "").strip());
        double last = meta.path("last-updated-ms").asDouble(0);
        Double age = last <= 0 ? null : Math.round((System.currentTimeMillis() - last) / 36_000.0) / 100.0;
        row.put("expectedHours", expected);
        row.put("ageHours", age);
        row.put("freshness", expected == null || age == null ? "" : age <= expected ? "fresh" : "late");
        return row;
    }

    private static ConnectorRows tables(IcebergConnector m, ConnectorCall call) {
        String only = call.params().getOrDefault("namespace", "").strip();
        if (!only.isEmpty() && !IDENT.matcher(only).matches()) throw ConnectorException.invalidParams("Not a namespace: " + only);
        String prefix = m.prefix(call.target());
        List<String> namespaces = new ArrayList<>();
        if (only.isEmpty()) {
            for (Json n : m.call(call.target(), "GET", prefix + "/namespaces", null).path("namespaces")) namespaces.add(n.get(0).asText(""));
        } else {
            namespaces.add(only);
        }
        var rows = new ArrayList<Map<String, Object>>();
        for (String ns : namespaces) {
            for (Json id : m.call(call.target(), "GET", prefix + "/namespaces/" + enc(ns) + "/tables", null).path("identifiers")) {
                String name = id.path("name").asText("");
                rows.add(describe(ns, name, load(m, call.target(), ns, name)));
                if (rows.size() > call.limit()) return IcebergConnector.rows(rows, call.limit(), "Tables of the Iceberg catalog");
            }
        }
        String freshness = call.params().getOrDefault("freshness", "");
        if (!freshness.isEmpty()) rows.removeIf(r -> !freshness.equals(r.get("freshness")));
        rows.sort(Comparator.comparing(r -> String.valueOf(r.get("table"))));
        return IcebergConnector.rows(rows, call.limit(), "Tables of the Iceberg catalog");
    }

    private static ConnectorRows columns(IcebergConnector m, ConnectorCall call) {
        String[] t = IcebergConnector.table(call);
        Json meta = load(m, call.target(), t[0], t[1]);
        Set<String> pii = new HashSet<>();
        for (String col : properties(meta).getOrDefault(PII, "").split(",")) if (!col.isBlank()) pii.add(col.strip());
        var rows = new ArrayList<Map<String, Object>>();
        int position = 0;
        for (Json f : schema(meta).path("fields")) {
            var row = new LinkedHashMap<String, Object>();
            String name = f.path("name").asText("");
            Json type = f.path("type");
            row.put("position", (double) ++position);
            row.put("column", name);
            row.put("type", type.isObject() ? type.path("type").asText("struct") : type.asText(""));
            row.put("required", "true".equals(f.path("required").asText("")));
            row.put("pii", pii.contains(name));
            row.put("description", f.path("doc").asText(""));
            rows.add(row);
        }
        return IcebergConnector.rows(rows, call.limit(), "Columns of an Iceberg table");
    }

    private static ConnectorRows snapshots(IcebergConnector m, ConnectorCall call) {
        String[] t = IcebergConnector.table(call);
        Json meta = load(m, call.target(), t[0], t[1]);
        String current = meta.path("current-snapshot-id").asText("");
        var rows = new ArrayList<Map<String, Object>>();
        for (Json s : meta.path("snapshots")) {
            Json sum = s.path("summary");
            var row = new LinkedHashMap<String, Object>();
            row.put("snapshot", s.path("snapshot-id").asText(""));
            row.put("time", time(s.path("timestamp-ms")));
            row.put("operation", sum.path("operation").asText(""));
            row.put("addedRows", number(sum.path("added-records")));
            row.put("totalRows", number(sum.path("total-records")));
            row.put("addedFiles", number(sum.path("added-data-files")));
            row.put("current", s.path("snapshot-id").asText("").equals(current));
            rows.add(row);
        }
        rows.sort(Comparator.comparing((Map<String, Object> r) -> String.valueOf(r.get("time"))).reversed());
        return IcebergConnector.rows(rows, call.limit(), "Snapshots of an Iceberg table");
    }

    /** Sets what describes a table (only the fields given): description, owner, layer, personal data, checks. */
    private static final class Describe implements ConnectorOperation {
        private final IcebergConnector m;

        Describe(IcebergConnector m) {
            this.m = m;
        }

        @Override public String id() { return "describe"; }
        @Override public OperationKind kind() { return OperationKind.WRITE; }
        @Override public String label() { return "Describe a table"; }
        @Override public List<ConnectorColumn> columns() { return List.of(); }

        @Override
        public List<ConnectorParam> params() {
            return List.of(p("table", true, "Table (namespace.table)", 250), p("description", false, "Description", 2000),
                    p("owner", false, "Owner", 200), new ConnectorParam("layer", false, "Layer", List.of("raw", "clean", "product"), 10),
                    p("piiColumns", false, "Columns with personal data (comma separated, - for none)", 2000),
                    p("checks", false, "Quality checks (JSON array of {name, sql} or {name, measure, min, max})", 8000),
                    p("freshnessHours", false, "Expected every (hours, - for none)", 8));
        }

        @Override
        public Map<String, Object> write(ConnectorCall call) {
            String[] t = IcebergConnector.table(call);
            var updates = new LinkedHashMap<String, String>();
            put(updates, call, "description", DESCRIPTION);
            put(updates, call, "owner", OWNER);
            put(updates, call, "layer", LAYER);
            put(updates, call, "piiColumns", PII);
            put(updates, call, "checks", CHECKS);
            put(updates, call, "freshnessHours", FRESHNESS);
            if (updates.containsKey(FRESHNESS) && !updates.get(FRESHNESS).isEmpty()
                    && !updates.get(FRESHNESS).matches("[0-9]{1,5}(\\.[0-9]{1,2})?")) {
                throw ConnectorException.invalidParams("Expected every: hours as a number");
            }
            if (updates.containsKey(LAYER) && !Set.of("raw", "clean", "product", "").contains(updates.get(LAYER))) {
                throw ConnectorException.invalidParams("The layer is raw, clean or product");
            }
            if (updates.containsKey(CHECKS) && !updates.get(CHECKS).isEmpty()) checks(updates.get(CHECKS));
            if (updates.isEmpty()) throw ConnectorException.invalidParams("Nothing to describe");
            m.call(call.target(), "POST", m.prefix(call.target()) + "/namespaces/" + enc(t[0]) + "/tables/" + enc(t[1]),
                    Map.of("requirements", List.of(), "updates", List.of(Map.of("action", "set-properties", "updates", updates))));
            return Map.of("table", t[0] + "." + t[1], "changed", String.join(", ", updates.keySet()));
        }

        /** A given value is set; "-" empties the property (an empty value means "leave as it is"). */
        private static void put(Map<String, String> updates, ConnectorCall call, String param, String property) {
            String v = call.params().get(param);
            if (v != null && !v.isBlank()) updates.put(property, "-".equals(v.strip()) ? "" : v.strip());
        }

        /** Checks are a JSON array of objects with a name and a SQL condition; refused before they reach the table. */
        private static void checks(String text) {
            Json parsed;
            try {
                parsed = Json.parse(text);
            } catch (RuntimeException e) {
                throw ConnectorException.invalidParams("The checks are not JSON");
            }
            if (!parsed.isArray()) throw ConnectorException.invalidParams("The checks are a JSON array");
            for (Json c : parsed) {
                String sql = c.path("sql").asText(""), measure = c.path("measure").asText("");
                if (c.path("name").asText("").isBlank() || (sql.isBlank() == measure.isBlank())) {
                    throw ConnectorException.invalidParams("Every check has a name and either a sql condition or a measure");
                }
                if ((sql + measure).contains(";")) throw ConnectorException.invalidParams("A check is one expression, without ;");
                String severity = c.path("severity").asText("critical");
                if (!Set.of("critical", "warning").contains(severity)) throw ConnectorException.invalidParams("Severity is critical or warning");
            }
        }
    }
}
