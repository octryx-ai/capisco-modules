package ai.octryx.capisco.modules.jupyterhub;

import java.util.List;
import java.util.Map;

/** Writes request bodies: maps, lists, text, numbers and booleans as JSON, text always escaped, keys in a fixed order. */
final class JsonOut {

    private JsonOut() {}

    static String write(Object value) {
        var out = new StringBuilder();
        write(value, out);
        return out.toString();
    }

    private static void write(Object v, StringBuilder out) {
        if (v == null) out.append("null");
        else if (v instanceof Map<?, ?> m) {
            out.append('{');
            boolean first = true;
            // a map without an order of its own is written sorted, so the same request is always the same text
            Map<?, ?> ordered = m;
            if (!(m instanceof java.util.LinkedHashMap<?, ?>) && !(m instanceof java.util.SortedMap<?, ?>)) {
                var sorted = new java.util.TreeMap<String, Object>();
                m.forEach((k, x) -> sorted.put(String.valueOf(k), x));
                ordered = sorted;
            }
            for (var e : ordered.entrySet()) {
                if (!first) out.append(',');
                first = false;
                text(String.valueOf(e.getKey()), out);
                out.append(':');
                write(e.getValue(), out);
            }
            out.append('}');
        } else if (v instanceof List<?> l) {
            out.append('[');
            for (int i = 0; i < l.size(); i++) {
                if (i > 0) out.append(',');
                write(l.get(i), out);
            }
            out.append(']');
        } else if (v instanceof Number || v instanceof Boolean) out.append(v);
        else text(String.valueOf(v), out);
    }

    private static void text(String s, StringBuilder out) {
        out.append('"');
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (ch < 0x20) out.append(String.format("\\u%04x", (int) ch));
                    else out.append(ch);
                }
            }
        }
        out.append('"');
    }
}
