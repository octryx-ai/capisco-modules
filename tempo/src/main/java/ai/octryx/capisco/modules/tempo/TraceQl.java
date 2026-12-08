package ai.octryx.capisco.modules.tempo;

import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.telemetry.TelemetryQuery;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/**
 * TraceQL written by the connector from the widget's filters: one spanset filter with the tenant condition, the root
 * service and operation, the status, the duration and attributes. Values are quoted, attribute names checked.
 */
final class TraceQl {

    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_.]{0,99}");

    private TraceQl() {}

    static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    static String literal(String text) {
        var out = new StringBuilder();
        for (char ch : text.toCharArray()) {
            if ("\\.^$|?*+()[]{}".indexOf(ch) >= 0) out.append('\\');
            out.append(ch);
        }
        return out.toString();
    }

    static String anyOf(Collection<String> values) {
        var j = new StringJoiner("|", "^(", ")$");
        values.forEach(v -> j.add(literal(v)));
        return j.toString();
    }

    /** The search query of a trace list; {@code errorsOnly} adds {@code status = error}. */
    static String search(String tenantCondition, TelemetryQuery q, boolean errorsOnly) {
        var parts = new ArrayList<String>();
        if (tenantCondition != null) parts.add(tenantCondition);
        q.include().forEach((f, v) -> parts.add(condition(f, v, true)));
        q.exclude().forEach((f, v) -> parts.add(condition(f, v, false)));
        if (q.text() != null && !q.text().isBlank()) parts.add("trace:rootName =~ " + quote("(?i).*" + literal(q.text().strip()) + ".*"));
        if (q.minDurationMs() != null && q.minDurationMs() > 0) parts.add("trace:duration >= " + q.minDurationMs() + "ms");
        if (errorsOnly) parts.add("status = error");
        return parts.isEmpty() ? "{}" : "{ " + String.join(" && ", parts) + " }";
    }

    private static String condition(String field, List<String> values, boolean keep) {
        String target = switch (field) {
            case "service" -> "trace:rootService";
            case "name" -> "trace:rootName";
            case "kind" -> "kind";
            case "status" -> "status";
            default -> attribute(field);
        };
        if (target.equals("status") || target.equals("kind")) {
            var j = new StringJoiner(keep ? " || " : " && ", "(", ")");
            for (String v : values) j.add(target + (keep ? " = " : " != ") + enumValue(target, v));
            return j.toString();
        }
        if (values.size() == 1) return target + (keep ? " = " : " != ") + quote(values.get(0));
        return target + (keep ? " =~ " : " !~ ") + quote(anyOf(values));
    }

    private static String attribute(String field) {
        String name = field.startsWith("attr.") ? "span." + field.substring(5)
                : field.startsWith("resource.") ? field : "span." + field;
        String bare = name.substring(name.indexOf('.') + 1);
        if (!NAME.matcher(bare).matches()) throw ConnectorException.invalidParams("Not a field of these traces: " + field);
        return name;
    }

    private static String enumValue(String target, String value) {
        String v = value.toLowerCase().replace("status_code_", "").replace("span_kind_", "");
        var allowed = target.equals("status") ? List.of("error", "ok", "unset")
                : List.of("server", "client", "producer", "consumer", "internal", "unspecified");
        if (!allowed.contains(v)) throw ConnectorException.invalidParams("Not a " + target + ": " + value);
        return v;
    }
}
