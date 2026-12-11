package ai.octryx.capisco.modules.rulemanager.engine;

import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalCodec;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalCodec.PublishedRuleEntry;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.CanonicalCondition;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.EntryValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.ListRefValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.NumberValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.TextValue;
import ai.octryx.capisco.modules.rulemanager.canonical.RuleValidation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic static quality & consolidation analyzer for ordered rule sets.
 *
 * <p>Identifies order-safe rule merges, oversized inline value lists, shadowed/unreachable rules,
 * shared inline value clusters, and duplicate/whitespace hygiene issues without domain hardcoding.
 */
public final class RuleQualityAnalyzer {

    private static final Set<String> MERGEABLE_OPS = Set.of(
            "EQUALS", "IN", "MATCHES", "CONTAINS", "STARTS_WITH", "ENDS_WITH");
    private static final Set<String> UPPER_THRESHOLD_OPS = Set.of(
            "GREATER_THAN", "GREATER_OR_EQUAL");
    private static final int INLINE_LIST_WARN_THRESHOLD = 25;

    private RuleQualityAnalyzer() {}

    public record RuleRef(String uuid, int position, Integer ruleNumber, String name) {}

    public record TierEntry(
            String ruleUuid,
            int position,
            Integer ruleNumber,
            String ruleName,
            String thresholdLabel,
            BigDecimal thresholdValue,
            int valueCount,
            int redundantOverlapCount,
            boolean alreadyListRef) {}

    public record Finding(
            String id,
            String kind,      // MERGE_CANDIDATE, THRESHOLD_FAMILY, OVERSIZED_INLINE, SHADOWED_RULE, VALUE_HYGIENE, SHARED_CLUSTER, INACTIVE_RULES
            String severity,  // HIGH, MEDIUM, LOW
            String title,
            String summary,
            String recommendation,
            List<RuleRef> rules,
            boolean orderSafe,
            boolean autoMergeable,
            String varyingVariable,
            String varyingOperator,
            int combinedValueCount,
            boolean suggestList,
            int rulesSaved,
            String thresholdVariable,
            int overlapCount,
            List<TierEntry> tiers) {

        /** Convenience constructor for non-family findings. */
        public Finding(String id, String kind, String severity, String title, String summary,
                       String recommendation, List<RuleRef> rules, boolean orderSafe,
                       boolean autoMergeable, String varyingVariable, String varyingOperator,
                       int combinedValueCount, boolean suggestList, int rulesSaved) {
            this(id, kind, severity, title, summary, recommendation, rules, orderSafe,
                    autoMergeable, varyingVariable, varyingOperator, combinedValueCount,
                    suggestList, rulesSaved, null, 0, List.of());
        }
    }

    public record QualityReport(
            int qualityScore,
            int totalRules,
            int activeRules,
            int inactiveRules,
            int potentialRuleReduction,
            int targetRuleCount,
            int orderSafeMergeGroups,
            int highCount,
            int mediumCount,
            int lowCount,
            List<Finding> findings) {}

    public static QualityReport analyze(List<PublishedRuleEntry> entries) {
        List<PublishedRuleEntry> safe = entries == null ? List.of() : entries;
        List<PublishedRuleEntry> active = new ArrayList<>();
        List<PublishedRuleEntry> inactive = new ArrayList<>();
        for (PublishedRuleEntry e : safe) {
            if (Boolean.FALSE.equals(e.rule().active())) inactive.add(e);
            else active.add(e);
        }

        List<Finding> findings = new ArrayList<>();
        int seq = 0;

        // 1. Mergeable rule groups (same actions/scores + identical other conditions, differing in 1 variable)
        seq = detectMergeCandidates(active, findings, seq);

        // 2. Threshold-tiered rule families (same outcome + entity variable, stepped numeric thresholds)
        seq = detectThresholdFamilies(active, findings, seq);

        // 3. Shadowed / unreachable active rules (after unconditional rule or condition-superset of earlier rule)
        seq = detectShadowedRules(active, findings, seq);

        // 3. Oversized inline value sets (>256 HIGH, >=25 MEDIUM) & value hygiene (duplicates / edge whitespace)
        seq = detectInlineAndHygiene(active, findings, seq);

        // 4. Shared inline value clusters repeated across multiple rules -> candidate for one shared list
        seq = detectSharedClusters(active, findings, seq);

        // 5. Temporary / expiring rules past or approaching reviewBy date
        seq = detectExpiringRules(active, findings, seq);

        // 6. Inactive clutter summary
        if (!inactive.isEmpty()) {
            findings.add(new Finding(
                    "F-" + (++seq), "INACTIVE_RULES", "LOW",
                    inactive.size() + " inactive rule(s) in rule set",
                    "Inactive rules are skipped at runtime and add noise when reviewing order.",
                    "Remove obsolete inactive rules or archive them in version history.",
                    inactive.stream().limit(10).map(RuleQualityAnalyzer::refOf).toList(),
                    true, false, null, null, 0, false, inactive.size()));
        }

        int high = 0, medium = 0, low = 0, orderSafeMerges = 0, reduction = 0;
        Set<String> reducibleUuids = new LinkedHashSet<>();
        for (Finding f : findings) {
            switch (f.severity()) {
                case "HIGH" -> high++;
                case "MEDIUM" -> medium++;
                default -> low++;
            }
            if ("MERGE_CANDIDATE".equals(f.kind()) && f.orderSafe()) {
                orderSafeMerges++;
                for (int i = 1; i < f.rules().size(); i++) reducibleUuids.add(f.rules().get(i).uuid());
            } else if ("SHADOWED_RULE".equals(f.kind()) && !f.rules().isEmpty()) {
                reducibleUuids.add(f.rules().get(0).uuid());
            }
        }
        reduction = reducibleUuids.size();
        int score = Math.max(0, Math.min(100, 100 - high * 14 - medium * 6 - low * 2));

        return new QualityReport(
                score, safe.size(), active.size(), inactive.size(),
                reduction, Math.max(0, active.size() - reduction),
                orderSafeMerges, high, medium, low, findings);
    }

    private static int detectMergeCandidates(List<PublishedRuleEntry> active, List<Finding> findings, int seq) {
        Map<String, List<MergeSlot>> buckets = new LinkedHashMap<>();

        for (int i = 0; i < active.size(); i++) {
            PublishedRuleEntry e = active.get(i);
            CanonicalRule r = e.rule();
            String outcomeKey = outcomeSignature(r);
            List<CanonicalCondition> conds = r.conditions();
            if (conds.isEmpty()) continue;

            for (int cIdx = 0; cIdx < conds.size(); cIdx++) {
                CanonicalCondition varying = conds.get(cIdx);
                if (!isCombinableCondition(varying)) continue;

                String varName = varying.variable().techName().toUpperCase(Locale.ROOT);
                String op = varying.operator().toUpperCase(Locale.ROOT);
                String fixedCondKey = fixedConditionsSignature(conds, cIdx);
                String valueKind = varying.value() instanceof TextValue ? "TEXT" : "ENTRY";
                String bucketKey = outcomeKey + "||" + varName + "|" + op + "|"
                        + Boolean.TRUE.equals(varying.matchesWhenAbsent()) + "|" + valueKind + "||" + fixedCondKey;

                buckets.computeIfAbsent(bucketKey, k -> new ArrayList<>())
                        .add(new MergeSlot(i, e, varying, varName, op));
            }
        }

        Set<String> alreadyGrouped = new LinkedHashSet<>();
        for (List<MergeSlot> slots : buckets.values()) {
            // Keep distinct rules only
            List<MergeSlot> distinct = new ArrayList<>();
            Set<String> seenRule = new LinkedHashSet<>();
            for (MergeSlot s : slots) {
                if (seenRule.add(s.entry.uuid()) && !alreadyGrouped.contains(s.entry.uuid())) {
                    distinct.add(s);
                }
            }
            if (distinct.size() < 2) continue;

            int firstIdx = distinct.get(0).activeIndex;
            int lastIdx = distinct.get(distinct.size() - 1).activeIndex;
            String groupOutcome = outcomeSignature(distinct.get(0).entry.rule());
            Set<String> groupUuids = new LinkedHashSet<>();
            distinct.forEach(s -> groupUuids.add(s.entry.uuid()));

            // Order safety: check if any intervening active rule has a DIFFERENT outcome
            List<RuleRef> blockers = new ArrayList<>();
            for (int k = firstIdx + 1; k < lastIdx; k++) {
                PublishedRuleEntry between = active.get(k);
                if (!groupUuids.contains(between.uuid())
                        && !groupOutcome.equals(outcomeSignature(between.rule()))) {
                    blockers.add(refOf(between));
                }
            }
            boolean orderSafe = blockers.isEmpty();

            Set<String> combinedValues = new LinkedHashSet<>();
            boolean hasWildcards = false;
            for (MergeSlot s : distinct) {
                for (String v : extractStrings(s.condition.value())) {
                    combinedValues.add(v.trim());
                    if (ListPatternMatcher.hasUnescapedWildcard(v)) hasWildcards = true;
                }
            }

            boolean suggestList = combinedValues.size() > INLINE_LIST_WARN_THRESHOLD
                    || combinedValues.size() > RuleValidation.MAX_VALUES_PER_CONDITION;
            String varName = distinct.get(0).varName;
            String op = distinct.get(0).operator;
            int saved = distinct.size() - 1;

            String summary = distinct.size() + " active rules share identical actions and other conditions, differing only on "
                    + varName + " (" + combinedValues.size() + " combined values). "
                    + (orderSafe
                        ? "Order-safe: no intervening rule produces a different decision."
                        : "Caution: " + blockers.size() + " intervening rule(s) (e.g. #"
                            + blockers.get(0).position() + " " + blockers.get(0).name()
                            + ") produce a different decision — verify with Test & Simulate.");

            String rec = suggestList
                    ? "Merge into 1 rule backed by a Managed " + (hasWildcards ? "WILDCARD" : "EXACT_IGNORE_CASE")
                        + " list (" + combinedValues.size() + " values) — saves " + saved + " rule(s)."
                    : "Merge into 1 rule combining " + combinedValues.size() + " values on " + varName
                        + " — saves " + saved + " rule(s).";

            findings.add(new Finding(
                    "F-" + (++seq), "MERGE_CANDIDATE",
                    saved >= 3 ? "HIGH" : "MEDIUM",
                    "Merge " + distinct.size() + " rules on " + varName + " (-" + saved + " rules)",
                    summary, rec,
                    distinct.stream().map(s -> refOf(s.entry)).toList(),
                    orderSafe, orderSafe, varName, op, combinedValues.size(), suggestList, saved));

            distinct.forEach(s -> alreadyGrouped.add(s.entry.uuid()));
        }
        return seq;
    }

    /**
     * Detects threshold-tiered rule families: active rules sharing identical actions/scores,
     * the same entity variable (TEXT/ENTRY/LIST_REF), and identical other conditions, differing
     * only in a stepped numeric threshold (e.g. any amount, > 50, > 100, > 200, > 350).
     * Also detects redundant values in narrower tiers already covered by a broader tier.
     */
    private static int detectThresholdFamilies(List<PublishedRuleEntry> active, List<Finding> findings, int seq) {
        // First discover which numeric variables act as threshold splitters across the rule set
        Set<String> thresholdVars = new LinkedHashSet<>();
        for (PublishedRuleEntry e : active) {
            for (CanonicalCondition c : e.rule().conditions()) {
                if (isThresholdCondition(c)) {
                    thresholdVars.add(c.variable().techName().toUpperCase(Locale.ROOT));
                }
            }
        }
        if (thresholdVars.isEmpty()) return seq;

        Set<String> usedFamilyKeys = new LinkedHashSet<>();
        for (String threshVar : thresholdVars) {
            Map<String, List<TierSlot>> buckets = new LinkedHashMap<>();

            for (PublishedRuleEntry e : active) {
                CanonicalRule r = e.rule();
                List<CanonicalCondition> conds = r.conditions();
                int threshIdx = -1;
                BigDecimal threshVal = null;
                String threshLabel = "any";
                boolean multiThresh = false;

                for (int i = 0; i < conds.size(); i++) {
                    CanonicalCondition c = conds.get(i);
                    if (c.variable() != null && threshVar.equalsIgnoreCase(c.variable().techName())) {
                        if (threshIdx >= 0 || !isThresholdCondition(c)) {
                            multiThresh = true;
                            break;
                        }
                        threshIdx = i;
                        threshVal = thresholdNumber(c);
                        threshLabel = ("GREATER_OR_EQUAL".equalsIgnoreCase(c.operator()) ? ">= " : "> ")
                                + (threshVal == null ? "" : threshVal.stripTrailingZeros().toPlainString());
                    }
                }
                if (multiThresh) continue;

                String outcomeSig = outcomeSignature(r);
                for (int eIdx = 0; eIdx < conds.size(); eIdx++) {
                    if (eIdx == threshIdx) continue;
                    CanonicalCondition entity = conds.get(eIdx);
                    if (!isFamilyEntityCondition(entity)) continue;

                    String entityVar = entity.variable().techName().toUpperCase(Locale.ROOT);
                    String op = entity.operator().toUpperCase(Locale.ROOT);
                    String fixedSig = fixedConditionsSignatureExcluding(conds, eIdx, threshIdx);
                    String key = outcomeSig + "||" + threshVar + "||" + entityVar + "|" + op + "||" + fixedSig;
                    buckets.computeIfAbsent(key, k -> new ArrayList<>())
                            .add(new TierSlot(e, entity, entityVar, op, threshLabel, threshVal));
                }
            }

            for (Map.Entry<String, List<TierSlot>> b : buckets.entrySet()) {
                List<TierSlot> slots = b.getValue();
                if (slots.size() < 2) continue;

                // Must have at least 2 distinct threshold levels (otherwise it's a plain MERGE_CANDIDATE)
                Set<String> distinctLevels = new LinkedHashSet<>();
                slots.forEach(s -> distinctLevels.add(s.thresholdLabel));
                if (distinctLevels.size() < 2) continue;

                List<String> sortedIds = slots.stream().map(s -> s.entry.uuid()).sorted().toList();
                String dedupKey = threshVar + "|" + slots.get(0).entityVar + "|" + String.join(",", sortedIds);
                if (!usedFamilyKeys.add(dedupKey)) continue;

                // Sort tiers broadest -> narrowest ("any" first, then ascending numeric threshold)
                slots.sort(Comparator.comparing((TierSlot s) -> s.thresholdValue != null)
                        .thenComparing(s -> s.thresholdValue == null ? BigDecimal.ZERO : s.thresholdValue)
                        .thenComparingInt(s -> s.entry.position()));

                Set<String> coveredValues = new LinkedHashSet<>();
                int totalValues = 0;
                int totalOverlaps = 0;
                boolean hasInline = false;
                List<TierEntry> tiers = new ArrayList<>(slots.size());

                for (TierSlot s : slots) {
                    boolean isListRef = s.entityCond.value() instanceof ListRefValue;
                    List<String> vals = extractStrings(s.entityCond.value());
                    if (!isListRef) hasInline = true;
                    int redundant = 0;
                    Set<String> tierNorm = new LinkedHashSet<>();
                    for (String v : vals) {
                        String norm = v.trim().toLowerCase(Locale.ROOT);
                        if (norm.isEmpty()) continue;
                        if (coveredValues.contains(norm)) redundant++;
                        tierNorm.add(norm);
                    }
                    coveredValues.addAll(tierNorm);
                    totalValues += vals.size();
                    totalOverlaps += redundant;
                    tiers.add(new TierEntry(
                            s.entry.uuid(), s.entry.position(), s.entry.rule().number(),
                            s.entry.rule().name(), s.thresholdLabel, s.thresholdValue,
                            vals.size(), redundant, isListRef));
                }

                String entityVar = slots.get(0).entityVar;
                String tierDesc = tiers.stream().map(TierEntry::thresholdLabel).distinct()
                        .reduce((x, y) -> x + " -> " + y).orElse("");

                String summary = tiers.size() + " rules form a stepped threshold family on " + entityVar
                        + " split by " + threshVar + " (" + tierDesc + ", " + totalValues + " total inline values)"
                        + (totalOverlaps > 0
                            ? " — including " + totalOverlaps + " redundant value(s) already covered by a broader tier."
                            : ".");

                String rec = totalOverlaps > 0
                        ? "Remove " + totalOverlaps + " redundant cross-tier value(s) and back each tier with a named Managed List."
                        : hasInline
                            ? "Back each threshold tier with a named Managed List so values can be maintained cleanly in one place."
                            : "Family is cleanly backed by Managed Lists across " + tiers.size() + " threshold tiers.";

                findings.add(new Finding(
                        "F-" + (++seq), "THRESHOLD_FAMILY",
                        (totalOverlaps > 0 || totalValues > RuleValidation.MAX_VALUES_PER_CONDITION) ? "HIGH" : "MEDIUM",
                        "Threshold family: " + tiers.size() + " tiered rules on " + entityVar + " by " + threshVar,
                        summary, rec,
                        slots.stream().map(s -> refOf(s.entry)).toList(),
                        true, false, entityVar, slots.get(0).operator,
                        totalValues, hasInline, 0, threshVar, totalOverlaps, tiers));
            }
        }
        return seq;
    }

    private static boolean isThresholdCondition(CanonicalCondition c) {
        if (c == null || c.variable() == null || c.variable().techName() == null || c.operator() == null) return false;
        if (!UPPER_THRESHOLD_OPS.contains(c.operator().trim().toUpperCase(Locale.ROOT))) return false;
        return c.value() instanceof NumberValue nv && nv.ranges().size() == 1 && thresholdNumber(c) != null;
    }

    public static BigDecimal thresholdNumber(CanonicalCondition c) {
        if (!(c.value() instanceof NumberValue nv) || nv.ranges().isEmpty()) return null;
        var r = nv.ranges().get(0);
        return r.low() != null ? r.low() : r.high();
    }

    private static boolean isFamilyEntityCondition(CanonicalCondition c) {
        if (isCombinableCondition(c)) return true;
        return c != null && c.variable() != null && c.variable().techName() != null
                && c.value() instanceof ListRefValue
                && ("IN_LIST".equalsIgnoreCase(c.operator()) || "NOT_IN_LIST".equalsIgnoreCase(c.operator()));
    }

    private static String fixedConditionsSignatureExcluding(List<CanonicalCondition> conds, int skipA, int skipB) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < conds.size(); i++) {
            if (i != skipA && i != skipB) parts.add(CanonicalCodec.toJson(conds.get(i)));
        }
        parts.sort(String::compareTo);
        return CanonicalCodec.sha256(String.join("|", parts));
    }

    private static int detectShadowedRules(List<PublishedRuleEntry> active, List<Finding> findings, int seq) {
        List<Set<String>> condKeySets = new ArrayList<>(active.size());
        for (PublishedRuleEntry e : active) {
            Set<String> set = new LinkedHashSet<>();
            for (CanonicalCondition c : e.rule().conditions()) {
                set.add(CanonicalCodec.toJson(c));
            }
            condKeySets.add(set);
        }

        for (int i = 1; i < active.size(); i++) {
            PublishedRuleEntry later = active.get(i);
            if (later.rule().actions().isEmpty() || Boolean.TRUE.equals(later.rule().shadowOnly())) continue;
            Set<String> laterSet = condKeySets.get(i);

            for (int j = 0; j < i; j++) {
                PublishedRuleEntry earlier = active.get(j);
                if (earlier.rule().actions().isEmpty() || Boolean.TRUE.equals(earlier.rule().shadowOnly())) continue;
                Set<String> earlierSet = condKeySets.get(j);

                boolean subsumed = earlierSet.isEmpty() || laterSet.containsAll(earlierSet);
                if (subsumed) {
                    boolean exactDup = earlierSet.equals(laterSet);
                    String reason = earlierSet.isEmpty()
                            ? "Sits after unconditional rule #" + earlier.position() + " (" + earlier.rule().name() + ") which matches every record."
                            : exactDup
                                ? "Has identical conditions to earlier rule #" + earlier.position() + " (" + earlier.rule().name() + ")."
                                : "Every condition of earlier rule #" + earlier.position() + " (" + earlier.rule().name()
                                    + ") is already required here, so the earlier rule always decides first.";

                    findings.add(new Finding(
                            "F-" + (++seq), "SHADOWED_RULE", "HIGH",
                            (exactDup ? "Duplicate rule: " : "Unreachable rule: ") + later.rule().name(),
                            reason,
                            "Remove this shadowed rule or move it above #" + earlier.position() + " if it should take precedence.",
                            List.of(refOf(later), refOf(earlier)),
                            false, false, null, null, 0, false, 1));
                    break;
                }
            }
        }
        return seq;
    }

    private static int detectInlineAndHygiene(List<PublishedRuleEntry> active, List<Finding> findings, int seq) {
        for (PublishedRuleEntry e : active) {
            for (CanonicalCondition c : e.rule().conditions()) {
                String varName = c.variable() != null && c.variable().techName() != null
                        ? c.variable().techName() : "variable";
                List<String> vals = extractStrings(c.value());
                if (vals.isEmpty()) continue;

                // Oversized inline list check
                if (vals.size() > RuleValidation.MAX_VALUES_PER_CONDITION || vals.size() >= INLINE_LIST_WARN_THRESHOLD) {
                    int wildcards = (int) vals.stream().filter(ListPatternMatcher::hasUnescapedWildcard).count();
                    boolean overLimit = vals.size() > RuleValidation.MAX_VALUES_PER_CONDITION;
                    findings.add(new Finding(
                            "F-" + (++seq), "OVERSIZED_INLINE",
                            overLimit ? "HIGH" : "MEDIUM",
                            (overLimit ? "Exceeds 256 inline limit: " : "Large inline list: ")
                                    + vals.size() + " values on " + varName,
                            "Rule #" + e.position() + " (" + e.rule().name() + ") embeds " + vals.size()
                                    + " inline values" + (wildcards > 0 ? " (" + wildcards + " wildcards)" : "") + ".",
                            "Move values into a Managed " + (wildcards > 0 ? "WILDCARD" : "EXACT_IGNORE_CASE")
                                    + " list so updates do not require republishing the rule set.",
                            List.of(refOf(e)),
                            true, false, varName, c.operator(), vals.size(), true, 0));
                }

                // Hygiene: duplicates or edge whitespace
                Set<String> seen = new LinkedHashSet<>();
                int dupes = 0;
                int spaces = 0;
                for (String v : vals) {
                    if (v != null && !v.equals(v.trim())) spaces++;
                    String key = v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
                    if (!seen.add(key)) dupes++;
                }
                if (dupes > 0 || spaces > 0) {
                    findings.add(new Finding(
                            "F-" + (++seq), "VALUE_HYGIENE", "LOW",
                            "Value hygiene on " + varName + " (" + dupes + " dupes, " + spaces + " spaces)",
                            "Rule #" + e.position() + " (" + e.rule().name() + ") contains "
                                    + dupes + " duplicate value(s) and " + spaces + " leading/trailing space(s).",
                            "Open the rule and use the 1-click Clean button in the value editor.",
                            List.of(refOf(e)),
                            true, false, varName, c.operator(), vals.size(), false, 0));
                }
            }
        }
        return seq;
    }

    private static int detectSharedClusters(List<PublishedRuleEntry> active, List<Finding> findings, int seq) {
        Map<String, List<PublishedRuleEntry>> byCluster = new LinkedHashMap<>();
        Map<String, String> clusterVar = new LinkedHashMap<>();
        Map<String, Integer> clusterSize = new LinkedHashMap<>();

        for (PublishedRuleEntry e : active) {
            for (CanonicalCondition c : e.rule().conditions()) {
                List<String> vals = extractStrings(c.value());
                if (vals.size() < 3) continue;
                List<String> normalized = vals.stream()
                        .map(v -> v.trim().toLowerCase(Locale.ROOT))
                        .distinct().sorted().toList();
                if (normalized.size() < 3) continue;
                String varName = c.variable() != null ? c.variable().techName() : "";
                String sig = varName.toUpperCase(Locale.ROOT) + "|" + CanonicalCodec.sha256(String.join("\n", normalized));
                byCluster.computeIfAbsent(sig, k -> new ArrayList<>()).add(e);
                clusterVar.putIfAbsent(sig, varName);
                clusterSize.putIfAbsent(sig, normalized.size());
            }
        }

        for (Map.Entry<String, List<PublishedRuleEntry>> entry : byCluster.entrySet()) {
            List<PublishedRuleEntry> rules = entry.getValue().stream().distinct().toList();
            if (rules.size() < 2) continue;
            String varName = clusterVar.get(entry.getKey());
            int count = clusterSize.get(entry.getKey());
            findings.add(new Finding(
                    "F-" + (++seq), "SHARED_CLUSTER", "MEDIUM",
                    count + " identical values repeated across " + rules.size() + " rules (" + varName + ")",
                    "The same set of " + count + " inline values on " + varName
                            + " is copy-pasted across " + rules.size() + " rules.",
                    "Extract these " + count + " values into one shared Managed Value List referenced by all "
                            + rules.size() + " rules.",
                    rules.stream().map(RuleQualityAnalyzer::refOf).toList(),
                    true, false, varName, "IN_LIST", count, true, 0));
        }
        return seq;
    }

    private static int detectExpiringRules(List<PublishedRuleEntry> active, List<Finding> findings, int seq) {
        LocalDate today = LocalDate.now();
        for (PublishedRuleEntry e : active) {
            String raw = e.rule().reviewBy();
            if (raw == null || raw.isBlank()) continue;
            LocalDate due;
            try {
                due = LocalDate.parse(raw.trim());
            } catch (DateTimeParseException ignored) {
                continue;
            }
            long daysLeft = ChronoUnit.DAYS.between(today, due);
            if (daysLeft < 0) {
                findings.add(new Finding(
                        "F-" + (++seq), "EXPIRED_RULE", "HIGH",
                        "Expired temporary rule: " + e.rule().name(),
                        "Rule #" + e.position() + " expired on " + due + " (" + Math.abs(daysLeft) + " day(s) ago).",
                        "Review whether this temporary rule is still needed, extend its review date, or remove it.",
                        List.of(refOf(e)), true, false, null, null, 0, false, 1));
            } else if (daysLeft <= 7) {
                findings.add(new Finding(
                        "F-" + (++seq), "EXPIRED_RULE", "MEDIUM",
                        "Temporary rule review due in " + daysLeft + " day(s): " + e.rule().name(),
                        "Rule #" + e.position() + " is scheduled for review on " + due + ".",
                        "Verify if this rule should stay active or be retired after " + due + ".",
                        List.of(refOf(e)), true, false, null, null, 0, false, 0));
            }
        }
        return seq;
    }

    public static boolean isCombinableCondition(CanonicalCondition c) {
        if (c == null || c.variable() == null || c.variable().techName() == null || c.operator() == null) {
            return false;
        }
        if (!MERGEABLE_OPS.contains(c.operator().trim().toUpperCase(Locale.ROOT))) {
            return false;
        }
        return c.value() instanceof TextValue || c.value() instanceof EntryValue;
    }

    public static String outcomeSignature(CanonicalRule r) {
        return CanonicalCodec.sha256(CanonicalCodec.toJson(Map.of(
                "actions", r.actions(), "scores", r.scores())));
    }

    public static String fixedConditionsSignature(List<CanonicalCondition> conds, int skipIndex) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < conds.size(); i++) {
            if (i != skipIndex) parts.add(CanonicalCodec.toJson(conds.get(i)));
        }
        parts.sort(String::compareTo);
        return CanonicalCodec.sha256(String.join("|", parts));
    }

    public static List<String> extractStrings(CanonicalRule.Value value) {
        if (value instanceof TextValue tv) return tv.values();
        if (value instanceof EntryValue ev) {
            return ev.entries().stream().map(EntryValue.Entry::techValue).filter(v -> v != null).toList();
        }
        return List.of();
    }

    private static RuleRef refOf(PublishedRuleEntry e) {
        return new RuleRef(e.uuid(), e.position(), e.rule().number(), e.rule().name());
    }

    private record MergeSlot(int activeIndex, PublishedRuleEntry entry,
                             CanonicalCondition condition, String varName, String operator) {}

    private record TierSlot(PublishedRuleEntry entry, CanonicalCondition entityCond,
                            String entityVar, String operator, String thresholdLabel, BigDecimal thresholdValue) {}
}
