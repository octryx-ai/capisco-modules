package ai.octryx.capisco.modules.rulemanager.engine;

import ai.octryx.capisco.modules.rulemanager.canonical.RuleValidation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Validation and live pattern matching for managed value lists supporting
 * {@code EXACT}, {@code EXACT_IGNORE_CASE}, and {@code WILDCARD} match modes.
 *
 * <p>Wildcard semantics mirror {@code canonical-rule-engine} v1:
 * {@code *} matches any run of non-line-terminator characters, {@code ?} one
 * non-line-terminator character, {@code #} one ASCII digit, and backslash
 * escapes only {@code *}, {@code ?}, {@code #}, and {@code \}.
 */
public final class ListPatternMatcher {

    public static final String EXACT = "EXACT";
    public static final String EXACT_IGNORE_CASE = "EXACT_IGNORE_CASE";
    public static final String WILDCARD = "WILDCARD";
    public static final int MAX_WILDCARD_PATTERNS = 2_048;
    public static final int MAX_ENTRIES = 50_000;

    private ListPatternMatcher() {}

    public record InvalidPattern(int index, String value, String message) {}

    public record TestResult(
            boolean matched,
            String matchedEntry,
            String matchMode,
            int totalEntries,
            int wildcardEntries,
            List<InvalidPattern> invalidPatterns) {}

    public static String normalizeMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return EXACT;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case EXACT, EXACT_IGNORE_CASE, WILDCARD -> upper;
            default -> throw new IllegalArgumentException(
                    "Unsupported list match mode: " + raw + ". Use EXACT, EXACT_IGNORE_CASE, or WILDCARD.");
        };
    }

    /** Wire name expected by {@code canonical-rule-engine-runner}. */
    public static String wireMode(String matchMode) {
        return normalizeMode(matchMode).toLowerCase(Locale.ROOT);
    }

    public static boolean hasUnescapedWildcard(String value) {
        if (value == null) {
            return false;
        }
        boolean escaped = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (escaped) {
                escaped = false;
            } else if (c == '\\') {
                escaped = true;
            } else if (c == '*' || c == '?' || c == '#') {
                return true;
            }
        }
        return false;
    }

    public static void validateForSave(String matchMode, List<String> entries) {
        String mode = normalizeMode(matchMode);
        if (entries == null) {
            return;
        }
        if (entries.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException(
                    "A value list may contain at most " + MAX_ENTRIES + " entries.");
        }
        if (!WILDCARD.equals(mode)) {
            return;
        }
        int wildcards = 0;
        for (int i = 0; i < entries.size(); i++) {
            String entry = entries.get(i);
            if (entry == null) {
                continue;
            }
            if (!RuleValidation.escapingValid(entry)) {
                throw new IllegalArgumentException(
                        "Invalid wildcard escape at entry #" + (i + 1) + " ('" + entry
                                + "'): backslash may only precede *, ?, #, or \\.");
            }
            if (hasUnescapedWildcard(entry)) {
                wildcards++;
                if (wildcards > MAX_WILDCARD_PATTERNS) {
                    throw new IllegalArgumentException(
                            "A wildcard list may contain at most " + MAX_WILDCARD_PATTERNS + " wildcard patterns.");
                }
            }
        }
    }

    public static TestResult test(String matchMode, List<String> entries, String sample) {
        String mode = normalizeMode(matchMode);
        List<String> safeEntries = entries == null ? List.of() : entries;
        List<InvalidPattern> invalid = new ArrayList<>();
        int wildcardCount = 0;

        if (EXACT.equals(mode)) {
            String matched = null;
            if (sample != null) {
                for (String entry : safeEntries) {
                    if (sample.equals(entry)) {
                        matched = entry;
                        break;
                    }
                }
            }
            return new TestResult(matched != null, matched, mode, safeEntries.size(), 0, List.of());
        }

        if (EXACT_IGNORE_CASE.equals(mode)) {
            String matched = null;
            if (sample != null) {
                for (String entry : safeEntries) {
                    if (entry != null && sample.equalsIgnoreCase(entry)) {
                        matched = entry;
                        break;
                    }
                }
            }
            return new TestResult(matched != null, matched, mode, safeEntries.size(), 0, List.of());
        }

        List<String> exactEntries = new ArrayList<>();
        Map<String, Pattern> compiledWildcards = new LinkedHashMap<>();
        for (int i = 0; i < safeEntries.size(); i++) {
            String entry = safeEntries.get(i);
            if (entry == null) {
                continue;
            }
            if (!RuleValidation.escapingValid(entry)) {
                invalid.add(new InvalidPattern(i, entry, "Backslash may only precede *, ?, #, or \\."));
                if (hasUnescapedWildcard(entry)) wildcardCount++;
                continue;
            }
            if (hasUnescapedWildcard(entry)) {
                wildcardCount++;
                compiledWildcards.putIfAbsent(entry, compileWildcard(entry));
            } else {
                exactEntries.add(unescapeLiteral(entry));
            }
        }

        if (sample != null) {
            for (String exact : exactEntries) {
                if (sample.equalsIgnoreCase(exact)) {
                    return new TestResult(true, exact, mode, safeEntries.size(), wildcardCount, List.copyOf(invalid));
                }
            }
            String sampleLower = sample.toLowerCase(Locale.ROOT);
            for (Map.Entry<String, Pattern> entry : compiledWildcards.entrySet()) {
                if (entry.getValue().matcher(sampleLower).matches()) {
                    return new TestResult(true, entry.getKey(), mode, safeEntries.size(), wildcardCount,
                            List.copyOf(invalid));
                }
            }
        }

        return new TestResult(false, null, mode, safeEntries.size(), wildcardCount, List.copyOf(invalid));
    }

    /** Matches a single text value against a canonical wildcard/literal pattern (case-insensitive). */
    public static boolean matchesWildcard(String pattern, String value) {
        if (pattern == null || value == null) {
            return false;
        }
        if (!hasUnescapedWildcard(pattern)) {
            return value.equalsIgnoreCase(unescapeLiteral(pattern));
        }
        return compileWildcard(pattern).matcher(value.toLowerCase(Locale.ROOT)).matches();
    }

    private static String unescapeLiteral(String raw) {
        if (raw.indexOf('\\') < 0) {
            return raw;
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                sb.append(raw.charAt(++i));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static Pattern compileWildcard(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        StringBuilder regex = new StringBuilder("^");
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c == '\\' && i + 1 < lower.length()) {
                char next = lower.charAt(++i);
                regex.append(Pattern.quote(String.valueOf(next)));
            } else if (c == '*') {
                regex.append("[^\\n\\r\\u0085\\u2028\\u2029]*");
            } else if (c == '?') {
                regex.append("[^\\n\\r\\u0085\\u2028\\u2029]");
            } else if (c == '#') {
                regex.append("[0-9]");
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        regex.append('$');
        return Pattern.compile(regex.toString());
    }
}
