package ai.octryx.capisco.modules.loki;

import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryQuery;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/**
 * LogQL written by the connector, never by the reader: a stream selector with the tenant matcher and the label
 * filters, then the line and field filters. Every value is quoted; every label name is checked.
 */
final class LogQl {

    static final Pattern LABEL = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]{0,63}");
    private static final Pattern TRACE = Pattern.compile("[0-9a-fA-F]{8,64}");

    private LogQl() {}

    static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    /** A regular expression that matches exactly one of the values. */
    static String anyOf(Collection<String> values) {
        var j = new StringJoiner("|", "^(", ")$");
        values.forEach(v -> j.add(literal(v)));
        return j.toString();
    }

    /** The text as a regular expression that matches it literally. */
    static String literal(String text) {
        var out = new StringBuilder();
        for (char ch : text.toCharArray()) {
            if ("\\.^$|?*+()[]{}".indexOf(ch) >= 0) out.append('\\');
            out.append(ch);
        }
        return out.toString();
    }

    /** A widget field as a Loki label: service and severity map to the configured labels, dots become underscores. */
    static String labelOf(String field, LokiConnector c) {
        String name = switch (field) {
            case "service" -> c.serviceLabel();
            case "severity" -> c.severityLabel();
            case "host" -> c.hostLabel();
            default -> field.startsWith("attr.") ? field.substring(5) : field.startsWith("resource.") ? field.substring(9) : field;
        };
        name = name.replace('.', '_').replace('-', '_');
        if (!LABEL.matcher(name).matches() || name.startsWith("__") || name.equals(c.tenantLabel())) {
            throw new ConnectorException(ConnectorException.BAD_REQUEST, "invalidParams", "Not a field of these logs: " + field);
        }
        return name;
    }

    /** The stream selector: tenant first, then included and excluded stream labels; never empty. */
    static String selector(String tenantMatcher, TelemetryQuery q, LokiConnector c, List<String> streamFields) {
        var parts = new ArrayList<String>();
        if (tenantMatcher != null) parts.add(tenantMatcher);
        q.include().forEach((f, v) -> { if (streamFields.contains(f)) parts.add(condition(labelOf(f, c), v, true)); });
        q.exclude().forEach((f, v) -> { if (streamFields.contains(f)) parts.add(condition(labelOf(f, c), v, false)); });
        if (parts.stream().noneMatch(p -> p.contains("=\"") || p.contains("=~\""))) parts.add(c.serviceLabel() + "=~\".+\"");
        return "{" + String.join(", ", parts) + "}";
    }

    /** Line and field filters after the selector: text (case-insensitive), trace id and the other fields. */
    static String pipeline(TelemetryQuery q, LokiConnector c, List<String> streamFields) {
        var out = new StringBuilder();
        if (q.text() != null && !q.text().isBlank()) out.append(" |~ ").append(quote("(?i)" + literal(q.text().strip())));
        if (q.traceId() != null && !q.traceId().isBlank()) {
            if (!TRACE.matcher(q.traceId()).matches()) throw ConnectorException.invalidParams("Not a trace id");
            out.append(" | trace_id=").append(quote(q.traceId()));
        }
        q.include().forEach((f, v) -> { if (!streamFields.contains(f)) out.append(" | ").append(condition(labelOf(f, c), v, true)); });
        q.exclude().forEach((f, v) -> { if (!streamFields.contains(f)) out.append(" | ").append(condition(labelOf(f, c), v, false)); });
        return out.toString();
    }

    static String condition(String label, List<String> values, boolean keep) {
        if (values.size() == 1) return label + (keep ? "=" : "!=") + quote(values.get(0));
        return label + (keep ? "=~" : "!~") + quote(anyOf(values));
    }
}
