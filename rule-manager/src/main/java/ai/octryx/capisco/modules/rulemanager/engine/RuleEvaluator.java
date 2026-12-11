package ai.octryx.capisco.modules.rulemanager.engine;

import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.CanonicalAction;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.CanonicalCondition;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.CanonicalScore;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.CompositeValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.EntryValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.ListRefValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.NumberValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.TextValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Deterministic in-process rule evaluator implementing {@code canonical-rule-engine} v1 semantics.
 *
 * <p>Evaluates ordered rules against a flat input record (case-insensitive variable names):
 * <ul>
 *   <li>Inactive rules are skipped and recorded in the trace.</li>
 *   <li>All conditions within a rule are AND-ed; short-circuit records the first failing condition.</li>
 *   <li>The first matching rule with actions decides the output variables; subsequent matching rules
 *       are marked {@code shadowed} while still accumulating any configured scores.</li>
 *   <li>Managed lists support {@code EXACT}, {@code EXACT_IGNORE_CASE}, and {@code WILDCARD} match modes.</li>
 * </ul>
 */
@Component
public class RuleEvaluator {

    public record ScoreBound(BigDecimal min, BigDecimal max) {}

    public record ListSnapshot(long id, String name, String matchMode, List<String> entries) {
        public ListSnapshot {
            matchMode = ListPatternMatcher.normalizeMode(matchMode);
            entries = entries == null ? List.of() : List.copyOf(entries);
        }
    }

    public record ListMatchTrace(
            int conditionIndex,
            String variable,
            long listId,
            String listName,
            String matchMode,
            boolean matched,
            String matchedEntry) {}

    public record RuleTrace(
            int ordinal,
            Integer ruleNumber,
            String name,
            boolean active,
            boolean fired,
            boolean skipped,
            boolean actionsApplied,
            boolean shadowed,
            boolean shadowOnly,
            Integer failedCondition,
            String reason,
            List<ListMatchTrace> listMatches) {}

    public record Outcome(
            Map<String, String> outputs,
            Map<String, BigDecimal> scores,
            List<RuleTrace> traces,
            Integer decidingOrdinal,
            boolean unevaluable) {}

    public Outcome evaluate(List<CanonicalRule> rules,
                            Map<String, String> rawInputs,
                            Map<String, ScoreBound> scoreBounds,
                            Map<Long, ListSnapshot> lists) {
        Map<String, String> inputs = normalizeInputs(rawInputs);
        Map<String, String> outputs = new LinkedHashMap<>();
        Map<String, BigDecimal> scores = new LinkedHashMap<>();
        List<RuleTrace> traces = new ArrayList<>(rules.size());
        Integer decidingOrdinal = null;
        boolean actionsLocked = false;

        for (int i = 0; i < rules.size(); i++) {
            CanonicalRule rule = rules.get(i);
            if (!rule.active()) {
                traces.add(new RuleTrace(i, rule.number(), rule.name(), false,
                        false, true, false, false, Boolean.TRUE.equals(rule.shadowOnly()), null, "Rule is inactive", List.of()));
                continue;
            }

            Integer failedIdx = null;
            String failReason = null;
            List<ListMatchTrace> listMatches = new ArrayList<>();

            for (int c = 0; c < rule.conditions().size(); c++) {
                CanonicalCondition cond = rule.conditions().get(c);
                String varKey = cond.variable() == null || cond.variable().techName() == null
                        ? "" : cond.variable().techName().trim().toUpperCase(Locale.ROOT);
                String actual = inputs.get(varKey);
                boolean ok = evalCondition(c, varKey, cond.operator(), cond.matchesWhenAbsent(),
                        cond.value(), actual, lists, listMatches);
                if (!ok) {
                    failedIdx = c;
                    failReason = "Condition #" + (c + 1) + " (" + varKey + " " + cond.operator() + ") did not match";
                    break;
                }
            }

            if (failedIdx != null) {
                traces.add(new RuleTrace(i, rule.number(), rule.name(), true,
                        false, false, false, false, Boolean.TRUE.equals(rule.shadowOnly()), failedIdx, failReason, listMatches));
                continue;
            }

            if (Boolean.TRUE.equals(rule.shadowOnly())) {
                traces.add(new RuleTrace(i, rule.number(), rule.name(), true,
                        true, false, false, false, true, null,
                        "Shadow mode (observe only) — matched without applying actions", listMatches));
                continue;
            }

            boolean applied = false;
            boolean shadowed = false;
            if (!rule.actions().isEmpty()) {
                if (!actionsLocked) {
                    for (CanonicalAction action : rule.actions()) {
                        if (action.variable() != null && action.variable().techName() != null) {
                            String outKey = action.variable().techName().trim().toUpperCase(Locale.ROOT);
                            outputs.put(outKey, renderActionValue(action.value()));
                        }
                    }
                    actionsLocked = true;
                    applied = true;
                    decidingOrdinal = i;
                } else {
                    shadowed = true;
                }
            }

            for (CanonicalScore s : rule.scores()) {
                if (s.variable() != null && s.variable().techName() != null && s.score() != null) {
                    String sk = s.variable().techName().trim().toUpperCase(Locale.ROOT);
                    BigDecimal next = scores.getOrDefault(sk, BigDecimal.ZERO).add(s.score());
                    ScoreBound bound = scoreBounds == null ? null : scoreBounds.get(sk);
                    if (bound != null) {
                        if (bound.min() != null && next.compareTo(bound.min()) < 0) next = bound.min();
                        if (bound.max() != null && next.compareTo(bound.max()) > 0) next = bound.max();
                    }
                    scores.put(sk, next);
                }
            }

            String reason = applied ? "Matched and decided outcome"
                    : shadowed ? "Matched but shadowed by an earlier rule"
                    : "Matched (score-only rule)";
            traces.add(new RuleTrace(i, rule.number(), rule.name(), true,
                    true, false, applied, shadowed, false, null, reason, listMatches));
        }

        return new Outcome(outputs, scores, traces, decidingOrdinal, false);
    }

    private boolean evalCondition(int condIndex,
                                  String varKey,
                                  String operator,
                                  boolean matchesWhenAbsent,
                                  Value value,
                                  String actual,
                                  Map<Long, ListSnapshot> lists,
                                  List<ListMatchTrace> listMatches) {
        if (value instanceof CompositeValue composite) {
            if (composite.all()) {
                for (var term : composite.terms()) {
                    if (!evalCondition(condIndex, varKey, term.operator(), matchesWhenAbsent,
                            term.value(), actual, lists, listMatches)) {
                        return false;
                    }
                }
                return true;
            } else {
                for (var term : composite.terms()) {
                    if (evalCondition(condIndex, varKey, term.operator(), matchesWhenAbsent,
                            term.value(), actual, lists, listMatches)) {
                        return true;
                    }
                }
                return false;
            }
        }

        String op = operator == null ? "" : operator.trim().toUpperCase(Locale.ROOT);
        boolean absent = actual == null;

        if ("IS_NULL".equals(op)) {
            return absent || actual.isEmpty();
        }
        if ("IS_NOT_NULL".equals(op)) {
            return !absent && !actual.isEmpty();
        }
        if (absent) {
            return matchesWhenAbsent;
        }

        if (value instanceof ListRefValue ref) {
            ListSnapshot snap = lists == null ? null : lists.get(ref.listId());
            List<String> members = snap == null ? List.of() : snap.entries();
            String mode = snap == null ? ListPatternMatcher.EXACT : snap.matchMode();
            String listName = snap != null ? snap.name() : ref.listName();
            ListPatternMatcher.TestResult res = ListPatternMatcher.test(mode, members, actual);
            listMatches.add(new ListMatchTrace(condIndex, varKey, ref.listId(), listName,
                    res.matchMode(), res.matched(), res.matchedEntry()));
            return isNegated(op) ? !res.matched() : res.matched();
        }

        if (value instanceof NumberValue nv) {
            BigDecimal num = parseNumber(actual);
            if (num == null) {
                return false;
            }
            return evalNumber(op, num, nv.ranges());
        }

        if (value instanceof EntryValue ev) {
            boolean found = false;
            for (var e : ev.entries()) {
                if (e.techValue() != null && actual.equalsIgnoreCase(e.techValue())) {
                    found = true;
                    break;
                }
            }
            return isNegated(op) ? !found : found;
        }

        if (value instanceof TextValue tv) {
            return evalText(op, actual, tv.values());
        }

        return false;
    }

    private static boolean evalNumber(String op, BigDecimal actual, List<NumberValue.Range> ranges) {
        if (ranges.isEmpty()) return false;
        return switch (op) {
            case "EQUALS", "IN" -> ranges.stream().anyMatch(r -> inRange(actual, r));
            case "NOT_EQUALS", "NOT_IN" -> ranges.stream().noneMatch(r -> inRange(actual, r));
            case "GREATER_THAN" -> ranges.stream().anyMatch(r -> boundOf(r) != null && actual.compareTo(boundOf(r)) > 0);
            case "GREATER_OR_EQUAL" -> ranges.stream().anyMatch(r -> boundOf(r) != null && actual.compareTo(boundOf(r)) >= 0);
            case "LESS_THAN" -> ranges.stream().anyMatch(r -> boundOf(r) != null && actual.compareTo(boundOf(r)) < 0);
            case "LESS_OR_EQUAL" -> ranges.stream().anyMatch(r -> boundOf(r) != null && actual.compareTo(boundOf(r)) <= 0);
            case "BETWEEN" -> ranges.stream().anyMatch(r -> inRange(actual, r));
            case "NOT_BETWEEN" -> ranges.stream().noneMatch(r -> inRange(actual, r));
            default -> false;
        };
    }

    private static BigDecimal boundOf(NumberValue.Range r) {
        return r.low() != null ? r.low() : r.high();
    }

    private static boolean inRange(BigDecimal actual, NumberValue.Range r) {
        boolean geLow = r.low() == null || actual.compareTo(r.low()) >= 0;
        boolean leHigh = r.high() == null || actual.compareTo(r.high()) <= 0;
        return geLow && leHigh;
    }

    private static boolean evalText(String op, String actual, List<String> values) {
        if (values.isEmpty()) return false;
        String lowerActual = actual.toLowerCase(Locale.ROOT);
        return switch (op) {
            case "EQUALS", "IN", "MATCHES" -> values.stream().anyMatch(v -> ListPatternMatcher.matchesWildcard(v, actual));
            case "NOT_EQUALS", "NOT_IN", "NOT_MATCHES" -> values.stream().noneMatch(v -> ListPatternMatcher.matchesWildcard(v, actual));
            case "CONTAINS" -> values.stream().anyMatch(v -> v != null && lowerActual.contains(v.toLowerCase(Locale.ROOT)));
            case "NOT_CONTAINS" -> values.stream().noneMatch(v -> v != null && lowerActual.contains(v.toLowerCase(Locale.ROOT)));
            case "STARTS_WITH" -> values.stream().anyMatch(v -> v != null && lowerActual.startsWith(v.toLowerCase(Locale.ROOT)));
            case "NOT_STARTS_WITH" -> values.stream().noneMatch(v -> v != null && lowerActual.startsWith(v.toLowerCase(Locale.ROOT)));
            case "ENDS_WITH" -> values.stream().anyMatch(v -> v != null && lowerActual.endsWith(v.toLowerCase(Locale.ROOT)));
            case "NOT_ENDS_WITH" -> values.stream().noneMatch(v -> v != null && lowerActual.endsWith(v.toLowerCase(Locale.ROOT)));
            default -> false;
        };
    }

    private static boolean isNegated(String op) {
        return op.startsWith("NOT_");
    }

    private static BigDecimal parseNumber(String raw) {
        try {
            return new BigDecimal(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Map<String, String> normalizeInputs(Map<String, String> raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw != null) {
            raw.forEach((k, v) -> {
                if (k != null && !k.isBlank()) {
                    out.put(k.trim().toUpperCase(Locale.ROOT), v);
                }
            });
        }
        return out;
    }

    public static String renderActionValue(Value value) {
        if (value == null) return null;
        if (value instanceof TextValue t && !t.values().isEmpty()) return t.values().get(0);
        if (value instanceof EntryValue e && !e.entries().isEmpty()) return e.entries().get(0).techValue();
        if (value instanceof NumberValue n && !n.ranges().isEmpty()) {
            var r = n.ranges().get(0);
            return r.low() != null ? r.low().toPlainString()
                    : r.high() != null ? r.high().toPlainString() : null;
        }
        if (value instanceof ListRefValue l) return String.valueOf(l.listId());
        return null;
    }
}
