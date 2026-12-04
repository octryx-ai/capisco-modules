package ai.octryx.capisco.modules.prometheus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The metric names a PromQL query reads (MetricsQL {@code WITH} templates only at the start), for the allow-list of
 * tenant-scoped callers. A small scanner, not a parser, that fails closed: a selector without a metric name, one by
 * {@code __name__}, a local name read as a metric or anything it does not understand is refused ({@link Unreadable}).
 */
final class PromqlNames {

    static final class Unreadable extends RuntimeException {
        Unreadable(String why) {
            super(why);
        }
    }

    private static final Set<String> KEYWORDS = Set.of("and", "or", "unless", "by", "without", "on", "ignoring",
            "group_left", "group_right", "bool", "offset", "inf", "nan", "start", "end");
    /** Aggregations may put their label list before the parenthesis: {@code sum by (tenant) (...)}. */
    private static final Set<String> AGGREGATIONS = Set.of("sum", "min", "max", "avg", "group", "stddev", "stdvar", "count",
            "count_values", "bottomk", "topk", "quantile", "limitk", "limit_ratio");
    private static final Set<String> LABEL_LISTS = Set.of("by", "without", "on", "ignoring", "group_left", "group_right");

    private static final Pattern TEMPLATE = Pattern.compile("(?i)^\\s*with\\s*\\(");
    private static final Pattern DEFINITION = Pattern.compile("^\\s*([A-Za-z_:][A-Za-z0-9_:]*)\\s*(\\(([^()]*)\\))?\\s*=(?![=~])");

    private PromqlNames() {}

    static Set<String> of(String query) {
        String q = query == null ? "" : query;
        Matcher template = TEMPLATE.matcher(q);
        if (!template.find()) return scan(q);
        int open = template.end() - 1;
        int close = close(q, open, '(', ')');
        var locals = new HashSet<String>();
        var names = new TreeSet<String>();
        for (String definition : topLevel(q.substring(open + 1, close))) {
            Matcher head = DEFINITION.matcher(definition);
            if (!head.find()) throw new Unreadable("An unreadable WITH definition");
            String name = head.group(1);
            var args = new HashSet<String>();
            if (head.group(3) != null) {
                Arrays.stream(head.group(3).split(",")).map(String::trim).filter(a -> !a.isEmpty()).forEach(args::add);
            }
            for (String used : scan(definition.substring(head.end()))) {
                if (used.equals(name)) throw new Unreadable("A WITH definition uses itself");
                if (!locals.contains(used) && !args.contains(used)) names.add(used);
            }
            locals.add(name);
        }
        for (String used : scan(q.substring(close + 1))) if (!locals.contains(used)) names.add(used);
        if (!Collections.disjoint(names, locals)) throw new Unreadable("A WITH name is also read as a metric");
        return names;
    }

    /** The comma-separated parts at the top level of a bracket's content (strings and inner brackets kept whole). */
    private static List<String> topLevel(String content) {
        var parts = new ArrayList<String>();
        int depth = 0;
        int start = 0;
        for (int j = 0; j < content.length(); j++) {
            char ch = content.charAt(j);
            if (ch == '"' || ch == '\'' || ch == '`') {
                j = skipString(content, j) - 1;
            } else if (ch == '(' || ch == '[' || ch == '{') {
                depth++;
            } else if (ch == ')' || ch == ']' || ch == '}') {
                depth--;
            } else if (ch == ',' && depth == 0) {
                parts.add(content.substring(start, j));
                start = j + 1;
            }
        }
        if (!content.substring(start).isBlank()) parts.add(content.substring(start));
        return parts;
    }

    private static Set<String> scan(String q) {
        var names = new TreeSet<String>();
        int i = 0;
        int n = q.length();
        boolean afterName = false; // the last token was a metric name: a '{' now belongs to it
        while (i < n) {
            char c = q.charAt(i);
            if (c == '"' || c == '\'' || c == '`') {
                i = skipString(q, i);
            } else if (c == '#') {
                while (i < n && q.charAt(i) != '\n') i++;
            } else if (c == '{') {
                if (!afterName) throw new Unreadable("A selector without a metric name");
                int close = close(q, i, '{', '}');
                String matchers = q.substring(i + 1, close);
                if (matchers.contains("__name__")) throw new Unreadable("A selector names its metric by __name__");
                i = close + 1;
            } else if (c == '[') {
                i = close(q, i, '[', ']') + 1;
            } else if (c == '$') {
                i++;
                while (i < n && word(q.charAt(i))) i++;
            } else if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(q.charAt(i + 1)))) {
                while (i < n && (Character.isLetterOrDigit(q.charAt(i)) || q.charAt(i) == '.' || q.charAt(i) == '_'
                        || ((q.charAt(i) == '+' || q.charAt(i) == '-') && (q.charAt(i - 1) == 'e' || q.charAt(i - 1) == 'E')))) i++;
            } else if (wordStart(c)) {
                int start = i;
                while (i < n && word(q.charAt(i))) i++;
                String w = q.substring(start, i);
                int next = skipSpace(q, i);
                char after = next < n ? q.charAt(next) : 0;
                String lower = w.toLowerCase(Locale.ROOT);
                if (lower.equals("with") && after == '(') {
                    throw new Unreadable("A WITH template not at the start of the query");
                } else if (LABEL_LISTS.contains(lower) && after == '(') {
                    i = close(q, next, '(', ')') + 1;
                } else if (after == '(' || KEYWORDS.contains(lower) || AGGREGATIONS.contains(lower)) {
                    // a function, an aggregation or a keyword
                } else {
                    names.add(w);
                    afterName = true;
                    continue;
                }
            } else {
                if (!Character.isWhitespace(c)) afterName = false;
                i++;
                continue;
            }
            afterName = false;
        }
        return names;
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
        throw new Unreadable("An unclosed string");
    }

    /** Index of the bracket closing the one at {@code open}, strings inside skipped. */
    private static int close(String q, int open, char o, char c) {
        int depth = 0;
        int j = open;
        while (j < q.length()) {
            char ch = q.charAt(j);
            if (ch == '"' || ch == '\'' || ch == '`') {
                j = skipString(q, j);
                continue;
            }
            if (ch == o) depth++;
            else if (ch == c && --depth == 0) return j;
            j++;
        }
        throw new Unreadable("An unclosed " + o);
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
