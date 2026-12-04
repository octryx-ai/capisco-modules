package ai.octryx.capisco.modules.prometheus;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Puts the tenant matcher into every series selector of a PromQL query (metric names and label sets), keeping existing
 * matchers so a tenant matcher of the query is AND-ed and can only narrow; label lists, strings and ranges stay untouched.
 * A strict scanner, not a full parser: WITH templates, $variables, quoted label names, "or" in label sets, misplaced
 * keywords and anything unknown or unbalanced are refused.
 */
final class PromqlTenantRewriter {

    /** The query cannot be rewritten with certainty; it must not be sent for a tenant-scoped caller. */
    static final class Refused extends RuntimeException {
        Refused(String why) {
            super(why);
        }
    }

    private static final Set<String> AGGREGATIONS = Set.of("sum", "min", "max", "avg", "group", "stddev", "stdvar",
            "count", "count_values", "bottomk", "topk", "quantile", "limitk", "limit_ratio");
    private static final Set<String> BINARY = Set.of("and", "or", "unless", "atan2");
    private static final Pattern NUMBER = Pattern.compile("0[xX][0-9a-fA-F]+"
            + "|(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?|(?:[0-9]+(?:ms|[smhdwy]))+");
    private static final Pattern RANGE = Pattern.compile("[\\s0-9smhdwyi:.]+");
    private static final Pattern LABEL_LIST = Pattern.compile("[\\s,A-Za-z0-9_]*");
    private static final Pattern MATCHER = Pattern.compile("\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*(=~|!~|!=|=)\\s*");
    private static final Pattern LABEL = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    /** What came before: decides whether a keyword may stand here. */
    private enum Prev { OPEN, OPERAND, OPERATOR, AGGREGATION, ON_LIST }

    private PromqlTenantRewriter() {}

    /** {@code label="key"} for one tenant, {@code label=~"^(a|b)$"} for several; no tenant is refused. */
    static String matcher(String label, Set<String> keys) {
        if (label == null || !LABEL.matcher(label).matches() || label.startsWith("__")) throw new Refused("Invalid tenant label");
        if (keys == null || keys.isEmpty()) throw new Refused("No tenant");
        var sorted = new TreeSet<>(keys);
        if (sorted.size() == 1) return label + "=" + quote(sorted.first());
        var regex = new StringBuilder("^(");
        for (String k : sorted) regex.append(regex.length() > 2 ? "|" : "").append(regexLiteral(k));
        return label + "=~" + quote(regex.append(")$").toString());
    }

    static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    static String regexLiteral(String value) {
        var out = new StringBuilder();
        for (char c : value.toCharArray()) {
            if ("\\.+*?()|[]{}^$".indexOf(c) >= 0) out.append('\\');
            out.append(c);
        }
        return out.toString();
    }

    /** The query with {@code matcher} in every selector; {@link Refused} when that cannot be done with certainty. */
    static String rewrite(String query, String matcher) {
        if (query == null || query.isBlank()) throw new Refused("An empty query");
        String q = query;
        int n = q.length();
        var out = new StringBuilder(n + 64);
        Prev prev = Prev.OPEN;
        int depth = 0;
        boolean afterClose = false; // the last token was ')': a postfix by/without may follow
        int i = 0;
        while (i < n) {
            char c = q.charAt(i);
            boolean close = false;
            if (Character.isWhitespace(c)) {
                out.append(c);
                i++;
                continue;
            } else if (c == '#') {
                while (i < n && q.charAt(i) != '\n') i++;
                continue;
            } else if (c == '"' || c == '\'' || c == '`') {
                int end = skipString(q, i);
                out.append(q, i, end);
                i = end;
                prev = Prev.OPERAND;
            } else if (c == '{') {
                i = labelSet(q, i, matcher, out) + 1;
                prev = Prev.OPERAND;
            } else if (c == '[') {
                int end = q.indexOf(']', i);
                if (end < 0 || !RANGE.matcher(q.substring(i + 1, end)).matches()) throw new Refused("An unreadable range");
                out.append(q, i, end + 1);
                i = end + 1;
                prev = Prev.OPERAND;
            } else if (c == '(' || c == ',') {
                if (c == '(') depth++;
                else if (depth == 0) throw new Refused("A comma outside of brackets");
                out.append(c);
                i++;
                prev = Prev.OPEN;
            } else if (c == ')') {
                if (--depth < 0) throw new Refused("An unbalanced )");
                out.append(c);
                i++;
                prev = Prev.OPERAND;
                close = true;
            } else if ("+-*/%^=!<>@".indexOf(c) >= 0) {
                out.append(c);
                i++;
                prev = Prev.OPERATOR;
            } else if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(q.charAt(i + 1)))) {
                int start = i;
                while (i < n && (word(q.charAt(i)) || q.charAt(i) == '.'
                        || ((q.charAt(i) == '+' || q.charAt(i) == '-') && (q.charAt(i - 1) == 'e' || q.charAt(i - 1) == 'E')))) i++;
                String number = q.substring(start, i);
                if (!NUMBER.matcher(number).matches()) throw new Refused("An unreadable number " + number);
                out.append(number);
                prev = Prev.OPERAND;
            } else if (wordStart(c)) {
                int start = i;
                while (i < n && word(q.charAt(i))) i++;
                String w = q.substring(start, i);
                String lower = w.toLowerCase(Locale.ROOT);
                int next = skipSpace(q, i);
                char after = next < n ? q.charAt(next) : 0;
                if (lower.equals("by") || lower.equals("without")) {
                    if (prev != Prev.AGGREGATION && !(prev == Prev.OPERAND && afterClose)) throw misplaced(w);
                    i = labelList(q, i, next, out.append(w), true);
                    prev = prev == Prev.AGGREGATION ? Prev.AGGREGATION : Prev.OPERAND;
                } else if (lower.equals("on") || lower.equals("ignoring")) {
                    if (prev != Prev.OPERATOR) throw misplaced(w);
                    i = labelList(q, i, next, out.append(w), true);
                    prev = Prev.ON_LIST;
                } else if (lower.equals("group_left") || lower.equals("group_right")) {
                    if (prev != Prev.ON_LIST) throw misplaced(w);
                    i = labelList(q, i, next, out.append(w), false);
                    prev = Prev.OPERATOR;
                } else if (BINARY.contains(lower) || lower.equals("offset")) {
                    if (prev != Prev.OPERAND) throw misplaced(w);
                    out.append(w);
                    prev = Prev.OPERATOR;
                } else if (lower.equals("bool")) {
                    if (prev != Prev.OPERATOR || !afterComparison(out)) throw misplaced(w);
                    out.append(w);
                } else if (lower.equals("inf") || lower.equals("nan")) {
                    out.append(w);
                    prev = Prev.OPERAND;
                } else if (lower.equals("with") && after == '(') {
                    throw new Refused("A WITH template");
                } else if (AGGREGATIONS.contains(lower) && (after == '(' || startsWithModifier(q, next))) {
                    out.append(w);
                    prev = Prev.AGGREGATION;
                } else if (after == '(') {
                    out.append(w); // a function call
                    prev = Prev.OPERATOR;
                } else {
                    out.append(w);
                    if (after == '{') {
                        i = labelSet(q, next, matcher, out) + 1;
                    } else {
                        out.append('{').append(matcher).append('}');
                    }
                    prev = Prev.OPERAND;
                }
            } else {
                throw new Refused("An unsupported character '" + c + "'");
            }
            afterClose = close;
        }
        if (depth != 0) throw new Refused("An unclosed (");
        return out.toString();
    }

    /** Copies {@code {matchers}} at {@code open} with the tenant matcher added; returns the index of its '}'. */
    private static int labelSet(String q, int open, String matcher, StringBuilder out) {
        int n = q.length();
        var parts = new ArrayList<String>();
        int j = open + 1;
        Matcher m = MATCHER.matcher(q);
        while (true) {
            j = skipSpace(q, j);
            if (j >= n) throw new Refused("An unclosed {");
            if (q.charAt(j) == '}') break;
            if (!m.region(j, n).lookingAt()) throw new Refused("An unreadable label matcher");
            j = m.end();
            if (j >= n || "\"'`".indexOf(q.charAt(j)) < 0) throw new Refused("A label matcher without a string");
            int end = skipString(q, j);
            parts.add(m.group(1) + m.group(2) + q.substring(j, end));
            j = skipSpace(q, end);
            if (j < n && q.charAt(j) == ',') j++;
            else if (j >= n || q.charAt(j) != '}') throw new Refused("An unreadable label set");
        }
        parts.add(matcher);
        out.append('{').append(String.join(",", parts)).append('}');
        return j;
    }

    /** Copies the label list after a keyword unchanged; returns the index after it. */
    private static int labelList(String q, int i, int next, StringBuilder out, boolean required) {
        if (next >= q.length() || q.charAt(next) != '(') {
            if (required) throw new Refused("A label list without (");
            return i;
        }
        int end = q.indexOf(')', next);
        if (end < 0 || !LABEL_LIST.matcher(q.substring(next + 1, end)).matches()) throw new Refused("An unreadable label list");
        out.append(q, i, end + 1);
        return end + 1;
    }

    private static boolean startsWithModifier(String q, int at) {
        int end = at;
        while (end < q.length() && word(q.charAt(end))) end++;
        String w = q.substring(at, end).toLowerCase(Locale.ROOT);
        return w.equals("by") || w.equals("without");
    }

    private static boolean afterComparison(StringBuilder out) {
        int j = out.length() - 1;
        while (j >= 0 && Character.isWhitespace(out.charAt(j))) j--;
        return j >= 0 && "=<>".indexOf(out.charAt(j)) >= 0;
    }

    private static Refused misplaced(String keyword) {
        return new Refused("The keyword " + keyword + " in an unexpected place");
    }

    private static int skipString(String q, int i) {
        char quote = q.charAt(i);
        int j = i + 1;
        while (j < q.length()) {
            char c = q.charAt(j);
            if (c == '\\' && quote != '`') j += 2;
            else if (c == quote) return j + 1;
            else j++;
        }
        throw new Refused("An unclosed string");
    }

    private static int skipSpace(String q, int i) {
        while (i < q.length() && Character.isWhitespace(q.charAt(i))) i++;
        return i;
    }

    private static boolean wordStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_' || c == ':';
    }

    private static boolean word(char c) {
        return wordStart(c) || (c >= '0' && c <= '9');
    }
}
