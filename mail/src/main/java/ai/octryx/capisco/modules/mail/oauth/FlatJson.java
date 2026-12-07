package ai.octryx.capisco.modules.mail.oauth;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reads the flat JSON object of a token endpoint answer: string, number, boolean and null values at the top level.
 * Nested values are skipped; anything malformed is refused.
 */
final class FlatJson {

    private final String text;
    private int at;

    private FlatJson(String text) {
        this.text = text;
    }

    static Map<String, String> parse(String json) {
        FlatJson reader = new FlatJson(json == null ? "" : json.strip());
        return reader.object();
    }

    private Map<String, String> object() {
        Map<String, String> out = new LinkedHashMap<>();
        expect('{');
        space();
        if (peek() == '}') {
            at++;
            return out;
        }
        while (true) {
            space();
            String key = string();
            space();
            expect(':');
            space();
            char c = peek();
            if (c == '"') out.put(key, string());
            else if (c == '{' || c == '[') skipNested();
            else out.put(key, scalar());
            space();
            char next = text.charAt(at++);
            if (next == '}') return out;
            if (next != ',') throw new IllegalArgumentException("Malformed JSON");
        }
    }

    private String string() {
        expect('"');
        StringBuilder out = new StringBuilder();
        while (true) {
            char c = text.charAt(at++);
            if (c == '"') return out.toString();
            if (c != '\\') {
                out.append(c);
                continue;
            }
            char e = text.charAt(at++);
            switch (e) {
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case 'r' -> out.append('\r');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'u' -> {
                    out.append((char) Integer.parseInt(text.substring(at, at + 4), 16));
                    at += 4;
                }
                default -> out.append(e);
            }
        }
    }

    private String scalar() {
        int start = at;
        while (at < text.length() && ",}] \n\r\t".indexOf(text.charAt(at)) < 0) at++;
        String value = text.substring(start, at);
        return value.equals("null") ? null : value;
    }

    private void skipNested() {
        int depth = 0;
        boolean inString = false;
        do {
            char c = text.charAt(at++);
            if (inString) {
                if (c == '\\') at++;
                else if (c == '"') inString = false;
            } else if (c == '"') inString = true;
            else if (c == '{' || c == '[') depth++;
            else if (c == '}' || c == ']') depth--;
        } while (depth > 0);
    }

    private void expect(char c) {
        if (at >= text.length() || text.charAt(at) != c) throw new IllegalArgumentException("Malformed JSON");
        at++;
    }

    private char peek() {
        if (at >= text.length()) throw new IllegalArgumentException("Malformed JSON");
        return text.charAt(at);
    }

    private void space() {
        while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++;
    }
}
