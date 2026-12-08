package ai.octryx.capisco.modules.kubernetes;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A small, strict JSON reader for the store's answers - so the module depends on the module API and nothing else
 * (the host's JSON library is not part of the contract). The navigation mirrors the usual tree API: {@link #path}
 * never returns null (a missing node), {@link #get} does.
 */
final class Json implements Iterable<Json> {

    private static final Json MISSING = new Json(Kind.MISSING, null);
    /** Deeper nesting than any store answer has; guards the recursion. */
    private static final int MAX_DEPTH = 64;

    enum Kind { OBJECT, ARRAY, STRING, NUMBER, BOOLEAN, NULL, MISSING }

    private final Kind kind;
    private final Object value;

    private Json(Kind kind, Object value) {
        this.kind = kind;
        this.value = value;
    }

    /** Parses one JSON document; throws {@link IllegalArgumentException} on anything that is not valid JSON. */
    static Json parse(String text) {
        var reader = new Reader(text);
        Json out = reader.value(0);
        reader.space();
        if (reader.pos != text.length()) throw new IllegalArgumentException("Trailing characters at " + reader.pos);
        return out;
    }

    Json path(String field) {
        Json found = get(field);
        return found == null ? MISSING : found;
    }

    /** The field of an object, or null when absent (or this is no object). */
    @SuppressWarnings("unchecked")
    Json get(String field) {
        return kind == Kind.OBJECT ? ((Map<String, Json>) value).get(field) : null;
    }

    /** The element of an array, or null. */
    @SuppressWarnings("unchecked")
    Json get(int index) {
        if (kind != Kind.ARRAY) return null;
        var list = (List<Json>) value;
        return index >= 0 && index < list.size() ? list.get(index) : null;
    }

    @SuppressWarnings("unchecked")
    int size() {
        return switch (kind) {
            case ARRAY -> ((List<Json>) value).size();
            case OBJECT -> ((Map<String, Json>) value).size();
            default -> 0;
        };
    }

    /** The field names of an object, in their order; nothing for any other kind. */
    @SuppressWarnings("unchecked")
    Set<String> keys() {
        return kind == Kind.OBJECT ? ((Map<String, Json>) value).keySet() : Set.of();
    }

    boolean isArray() { return kind == Kind.ARRAY; }
    boolean isObject() { return kind == Kind.OBJECT; }
    boolean isNumber() { return kind == Kind.NUMBER; }
    boolean isNull() { return kind == Kind.NULL; }

    String asText() {
        return switch (kind) {
            case STRING -> (String) value;
            case NUMBER -> ((BigDecimal) value).toString();
            case BOOLEAN -> String.valueOf(value);
            case NULL -> "null";
            default -> "";
        };
    }

    String asText(String fallback) {
        return kind == Kind.MISSING || kind == Kind.NULL ? fallback : asText();
    }

    /** The number, or the fallback for anything that is no number. */
    double asDouble(double fallback) {
        return kind == Kind.NUMBER ? ((BigDecimal) value).doubleValue() : fallback;
    }

    /** As plain Java values (maps, lists, text, BigDecimal, Boolean, null), e.g. to write it out again. */
    @SuppressWarnings("unchecked")
    Object toPlain() {
        return switch (kind) {
            case OBJECT -> {
                var out = new LinkedHashMap<String, Object>();
                ((Map<String, Json>) value).forEach((k, v) -> out.put(k, v.toPlain()));
                yield out;
            }
            case ARRAY -> {
                var out = new ArrayList<Object>();
                ((List<Json>) value).forEach(v -> out.add(v.toPlain()));
                yield out;
            }
            case STRING, NUMBER, BOOLEAN -> value;
            default -> null;
        };
    }

    double asDouble() {
        return kind == Kind.NUMBER ? ((BigDecimal) value).doubleValue() : Double.parseDouble(asText());
    }

    /** Elements of an array; nothing for any other kind. */
    @Override
    @SuppressWarnings("unchecked")
    public Iterator<Json> iterator() {
        return kind == Kind.ARRAY ? ((List<Json>) value).iterator() : Collections.emptyIterator();
    }

    private static final class Reader {
        private final String s;
        private int pos;

        Reader(String s) {
            this.s = s;
        }

        void space() {
            while (pos < s.length() && " \t\r\n".indexOf(s.charAt(pos)) >= 0) pos++;
        }

        Json value(int depth) {
            if (depth > MAX_DEPTH) throw new IllegalArgumentException("Too deeply nested");
            space();
            if (pos >= s.length()) throw new IllegalArgumentException("Unexpected end");
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> object(depth);
                case '[' -> array(depth);
                case '"' -> new Json(Kind.STRING, string());
                case 't' -> literal("true", new Json(Kind.BOOLEAN, Boolean.TRUE));
                case 'f' -> literal("false", new Json(Kind.BOOLEAN, Boolean.FALSE));
                case 'n' -> literal("null", new Json(Kind.NULL, null));
                default -> number();
            };
        }

        private Json object(int depth) {
            pos++;
            var map = new LinkedHashMap<String, Json>();
            space();
            if (peek() == '}') { pos++; return new Json(Kind.OBJECT, map); }
            while (true) {
                space();
                if (peek() != '"') throw new IllegalArgumentException("Object key expected at " + pos);
                String key = string();
                space();
                expect(':');
                map.put(key, value(depth + 1));
                space();
                char c = next();
                if (c == '}') return new Json(Kind.OBJECT, map);
                if (c != ',') throw new IllegalArgumentException("',' or '}' expected at " + (pos - 1));
            }
        }

        private Json array(int depth) {
            pos++;
            var list = new ArrayList<Json>();
            space();
            if (peek() == ']') { pos++; return new Json(Kind.ARRAY, list); }
            while (true) {
                list.add(value(depth + 1));
                space();
                char c = next();
                if (c == ']') return new Json(Kind.ARRAY, list);
                if (c != ',') throw new IllegalArgumentException("',' or ']' expected at " + (pos - 1));
            }
        }

        private String string() {
            expect('"');
            var out = new StringBuilder();
            while (true) {
                char c = next();
                if (c == '"') return out.toString();
                if (c < 0x20) throw new IllegalArgumentException("Control character in string at " + (pos - 1));
                if (c != '\\') { out.append(c); continue; }
                char e = next();
                switch (e) {
                    case '"', '\\', '/' -> out.append(e);
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (pos + 4 > s.length()) throw new IllegalArgumentException("Bad escape");
                        out.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                        pos += 4;
                    }
                    default -> throw new IllegalArgumentException("Bad escape at " + (pos - 1));
                }
            }
        }

        private Json number() {
            int start = pos;
            while (pos < s.length() && "+-0123456789.eE".indexOf(s.charAt(pos)) >= 0) pos++;
            if (start == pos) throw new IllegalArgumentException("Unexpected character at " + pos);
            try {
                return new Json(Kind.NUMBER, new BigDecimal(s.substring(start, pos)));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Bad number at " + start);
            }
        }

        private Json literal(String word, Json out) {
            if (!s.startsWith(word, pos)) throw new IllegalArgumentException("Unexpected literal at " + pos);
            pos += word.length();
            return out;
        }

        private char peek() {
            return pos < s.length() ? s.charAt(pos) : '\0';
        }

        private char next() {
            if (pos >= s.length()) throw new IllegalArgumentException("Unexpected end");
            return s.charAt(pos++);
        }

        private void expect(char c) {
            if (next() != c) throw new IllegalArgumentException("'" + c + "' expected at " + (pos - 1));
        }
    }
}
