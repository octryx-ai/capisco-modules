package ai.octryx.capisco.modules.rulemanager.engine;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Dependency-free, diacritic-aware, typo-tolerant fuzzy matcher used across rules,
 * rule conditions/values, referenced managed list entries, and large variable catalogues.
 *
 * <p>Scoring hierarchy (higher is better):
 * <ol>
 *   <li>Exact normalized match (100)</li>
 *   <li>Prefix or word-boundary prefix match (85-92)</li>
 *   <li>Substring match (75)</li>
 *   <li>Damerau-Levenshtein typo match on any token (55-68: 1 edit for len >= 4, 2 edits for len >= 7)</li>
 *   <li>Ordered character subsequence match (35-45)</li>
 * </ol>
 */
public final class FuzzySearch {

    private FuzzySearch() {}

    public record FieldMatch(String field, String snippet, int score) {}

    public record Candidate(String field, String text) {}

    /** Normalizes case and strips accents/diacritics (e.g. "München" -> "munchen", "Straße" -> "strasse"). */
    public static String normalize(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String lower = raw.toLowerCase(Locale.ROOT).replace("ß", "ss");
        String decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD);
        StringBuilder sb = new StringBuilder(decomposed.length());
        for (int i = 0; i < decomposed.length(); i++) {
            char c = decomposed.charAt(i);
            if (Character.getType(c) != Character.NON_SPACING_MARK) {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    /**
     * Evaluates a multi-word query against a list of labeled text candidates (e.g. rule name,
     * condition variable, inline values, and referenced list entries). Every query token must
     * match at least one candidate; returns the best matching snippets and aggregate score.
     */
    public static List<FieldMatch> matchAllTokens(String query, List<Candidate> candidates) {
        String normQuery = normalize(query);
        if (normQuery.isEmpty() || candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        String[] tokens = normQuery.split("\\s+");
        List<FieldMatch> bestMatches = new ArrayList<>();

        for (String token : tokens) {
            if (token.isEmpty()) continue;
            FieldMatch bestForToken = null;
            for (Candidate c : candidates) {
                if (c == null || c.text() == null || c.text().isBlank()) continue;
                int s = scoreToken(token, c.text());
                if (s > 0 && (bestForToken == null || s > bestForToken.score())) {
                    bestForToken = new FieldMatch(c.field(), truncate(c.text(), 120), s);
                }
            }
            if (bestForToken == null) {
                return List.of();
            }
            bestMatches.add(bestForToken);
        }

        bestMatches.sort(Comparator.comparingInt(FieldMatch::score).reversed());
        return bestMatches;
    }

    /** Scores a single normalized query token against a raw candidate string (0 = no match). */
    public static int scoreToken(String normalizedToken, String rawCandidate) {
        String cand = normalize(rawCandidate);
        if (cand.isEmpty() || normalizedToken.isEmpty()) return 0;

        if (cand.equals(normalizedToken)) return 100;
        if (cand.startsWith(normalizedToken)) return 92;

        int subIdx = cand.indexOf(normalizedToken);
        if (subIdx >= 0) {
            char before = subIdx > 0 ? cand.charAt(subIdx - 1) : ' ';
            boolean wordBoundary = !Character.isLetterOrDigit(before);
            return wordBoundary ? 86 : 75;
        }

        // Token-wise Damerau-Levenshtein typo tolerance (e.g. "huas" -> "haus", "merchent" -> "merchant")
        int maxDist = normalizedToken.length() >= 7 ? 2 : normalizedToken.length() >= 4 ? 1 : 0;
        if (maxDist > 0) {
            String[] words = cand.split("[^a-z0-9]+");
            int bestWordScore = 0;
            for (String w : words) {
                if (w.isEmpty()) continue;
                int lenDiff = Math.abs(w.length() - normalizedToken.length());
                if (lenDiff <= maxDist) {
                    int dist = damerauLevenshtein(normalizedToken, w, maxDist);
                    if (dist <= maxDist) {
                        int score = dist == 1 ? 68 : 56;
                        if (score > bestWordScore) bestWordScore = score;
                    }
                }
                // Also check prefix of longer compound word (e.g. "huas" vs "hausbau" prefix "haus")
                if (w.length() > normalizedToken.length() + 1) {
                    String prefix = w.substring(0, normalizedToken.length());
                    int dist = damerauLevenshtein(normalizedToken, prefix, 1);
                    if (dist <= 1) {
                        bestWordScore = Math.max(bestWordScore, 62);
                    }
                }
            }
            if (bestWordScore > 0) return bestWordScore;
        }

        // Ordered subsequence fallback for short abbreviations (len >= 3, compact span)
        if (normalizedToken.length() >= 3) {
            int subseqScore = subsequenceScore(normalizedToken, cand);
            if (subseqScore > 0) return subseqScore;
        }

        return 0;
    }

    private static int damerauLevenshtein(String a, String b, int maxDist) {
        int m = a.length();
        int n = b.length();
        if (Math.abs(m - n) > maxDist) return maxDist + 1;
        int[][] d = new int[m + 1][n + 1];
        for (int i = 0; i <= m; i++) d[i][0] = i;
        for (int j = 0; j <= n; j++) d[0][j] = j;
        for (int i = 1; i <= m; i++) {
            int rowMin = maxDist + 1;
            for (int j = 1; j <= n; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                int val = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    val = Math.min(val, d[i - 2][j - 2] + 1);
                }
                d[i][j] = val;
                if (val < rowMin) rowMin = val;
            }
            if (rowMin > maxDist) return maxDist + 1;
        }
        return d[m][n];
    }

    private static int subsequenceScore(String needle, String haystack) {
        int ni = 0;
        int first = -1;
        int last = -1;
        for (int hi = 0; hi < haystack.length() && ni < needle.length(); hi++) {
            if (haystack.charAt(hi) == needle.charAt(ni)) {
                if (first < 0) first = hi;
                last = hi;
                ni++;
            }
        }
        if (ni < needle.length()) return 0;
        int span = (last - first) + 1;
        // Require reasonable compactness so random distant letters don't spam false positives
        if (span > needle.length() * 2 + 2) return 0;
        return span <= needle.length() + 2 ? 45 : 36;
    }

    private static String truncate(String s, int max) {
        if (s.length() <= max) return s;
        int end = max - 1;
        if (end > 0 && Character.isHighSurrogate(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end) + "…";
    }
}
