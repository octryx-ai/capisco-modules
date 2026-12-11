package ai.octryx.capisco.modules.rulemanager.canonical;

import ai.octryx.capisco.modules.rulemanager.module.RuleManagerExceptionHandler.ValidationException;
import ai.octryx.capisco.modules.rulemanager.module.RuleManagerExceptionHandler.ValidationException.Violation;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Rule validation enforcing {@code canonical-rule-engine} v1 contract bounds and escape rules.
 */
public final class RuleValidation {

    /** Hard v1 engine bound: at most 256 inline values per condition; larger sets belong in managed lists. */
    public static final int MAX_VALUES_PER_CONDITION = 256;
    public static final int MAX_CONDITIONS_PER_RULE = 64;
    public static final int MAX_ACTIONS_PER_RULE = 32;

    public static final Set<String> VALID_OPERATORS = Set.of(
            "EQUALS", "NOT_EQUALS",
            "GREATER_THAN", "GREATER_OR_EQUAL", "LESS_THAN", "LESS_OR_EQUAL",
            "BETWEEN", "NOT_BETWEEN",
            "IN", "NOT_IN",
            "IN_LIST", "NOT_IN_LIST",
            "IS_NULL", "IS_NOT_NULL",
            "MATCHES", "NOT_MATCHES",
            "CONTAINS", "NOT_CONTAINS",
            "STARTS_WITH", "NOT_STARTS_WITH",
            "ENDS_WITH", "NOT_ENDS_WITH"
    );

    private RuleValidation() {}

    /**
     * Checks canonical wildcard escaping: backslash may only precede {@code *}, {@code ?}, {@code #}, or {@code \}.
     */
    public static boolean escapingValid(String pattern) {
        if (pattern == null) {
            return true;
        }
        for (int i = 0; i < pattern.length(); i++) {
            if (pattern.charAt(i) == '\\') {
                if (i + 1 >= pattern.length()) {
                    return false;
                }
                char next = pattern.charAt(++i);
                if (next != '*' && next != '?' && next != '#' && next != '\\') {
                    return false;
                }
            }
        }
        return true;
    }

    public static void validate(CanonicalRule rule, Set<String> allowedVariables) {
        List<Violation> violations = new ArrayList<>();
        if (rule == null) {
            throw new ValidationException(List.of(new Violation("rule", "Rule payload is required.")));
        }
        if (rule.name() == null || rule.name().isBlank()) {
            violations.add(new Violation("name", "Rule name is required."));
        } else if (rule.name().length() > 250) {
            violations.add(new Violation("name", "Rule name must be at most 250 characters."));
        }

        if (rule.conditions().size() > MAX_CONDITIONS_PER_RULE) {
            violations.add(new Violation("conditions",
                    "A rule may have at most " + MAX_CONDITIONS_PER_RULE + " conditions."));
        }
        if (rule.actions().size() > MAX_ACTIONS_PER_RULE) {
            violations.add(new Violation("actions",
                    "A rule may have at most " + MAX_ACTIONS_PER_RULE + " actions."));
        }
        if (rule.actions().isEmpty() && rule.scores().isEmpty()) {
            violations.add(new Violation("actions", "A rule must define at least one action or score."));
        }

        for (int i = 0; i < rule.conditions().size(); i++) {
            var cond = rule.conditions().get(i);
            String prefix = "conditions[" + i + "]";
            if (cond.variable() == null || cond.variable().techName() == null || cond.variable().techName().isBlank()) {
                violations.add(new Violation(prefix + ".variable", "Condition variable is required."));
            } else if (allowedVariables != null && !allowedVariables.isEmpty()
                    && !allowedVariables.contains(cond.variable().techName().toUpperCase(Locale.ROOT))) {
                violations.add(new Violation(prefix + ".variable",
                        "Unknown variable '" + cond.variable().techName() + "' for this template."));
            }
            validateConditionOpAndValue(prefix, cond.operator(), cond.value(), violations);
        }

        for (int i = 0; i < rule.actions().size(); i++) {
            var action = rule.actions().get(i);
            String prefix = "actions[" + i + "]";
            if (action.variable() == null || action.variable().techName() == null || action.variable().techName().isBlank()) {
                violations.add(new Violation(prefix + ".variable", "Action output variable is required."));
            }
            if (action.value() == null) {
                violations.add(new Violation(prefix + ".value", "Action value is required."));
            }
        }

        if (!violations.isEmpty()) {
            throw new ValidationException(violations);
        }
    }

    private static void validateConditionOpAndValue(String prefix, String operator,
                                                    CanonicalRule.Value value, List<Violation> violations) {
        if (value instanceof CanonicalRule.CompositeValue composite) {
            if (composite.terms().isEmpty()) {
                violations.add(new Violation(prefix + ".value", "Composite condition must have at least one term."));
                return;
            }
            for (int t = 0; t < composite.terms().size(); t++) {
                var term = composite.terms().get(t);
                validateConditionOpAndValue(prefix + ".terms[" + t + "]", term.operator(), term.value(), violations);
            }
            return;
        }

        String op = operator == null ? "" : operator.trim().toUpperCase(Locale.ROOT);
        if (!VALID_OPERATORS.contains(op)) {
            violations.add(new Violation(prefix + ".operator", "Unsupported operator '" + operator + "'."));
            return;
        }

        if ("IS_NULL".equals(op) || "IS_NOT_NULL".equals(op)) {
            return;
        }

        if (value == null) {
            violations.add(new Violation(prefix + ".value", "Condition value is required for operator " + op + "."));
            return;
        }

        if (value instanceof CanonicalRule.TextValue tv) {
            if (tv.values().isEmpty()) {
                violations.add(new Violation(prefix + ".value", "At least one text value is required."));
            } else if (tv.values().size() > MAX_VALUES_PER_CONDITION) {
                violations.add(new Violation(prefix + ".value",
                        "At most " + MAX_VALUES_PER_CONDITION
                                + " inline values are allowed per condition. Move larger sets to a managed list."));
            }
            for (int j = 0; j < tv.values().size(); j++) {
                String v = tv.values().get(j);
                if (!escapingValid(v)) {
                    violations.add(new Violation(prefix + ".value[" + j + "]",
                            "Invalid wildcard escape in '" + v + "': backslash may only precede *, ?, #, or \\."));
                }
            }
        } else if (value instanceof CanonicalRule.EntryValue ev) {
            if (ev.entries().isEmpty()) {
                violations.add(new Violation(prefix + ".value", "Select at least one option or entry."));
            } else if (ev.entries().size() > MAX_VALUES_PER_CONDITION) {
                violations.add(new Violation(prefix + ".value",
                        "At most " + MAX_VALUES_PER_CONDITION + " inline entries are allowed per condition."));
            }
        } else if (value instanceof CanonicalRule.NumberValue nv) {
            if (nv.ranges().isEmpty()) {
                violations.add(new Violation(prefix + ".value", "At least one numeric value or range is required."));
            } else if (nv.ranges().size() > MAX_VALUES_PER_CONDITION) {
                violations.add(new Violation(prefix + ".value",
                        "At most " + MAX_VALUES_PER_CONDITION + " numeric values are allowed per condition."));
            }
            for (var r : nv.ranges()) {
                if (r.low() == null && r.high() == null) {
                    violations.add(new Violation(prefix + ".value", "Numeric range must specify a bound."));
                }
                if (r.low() != null && r.high() != null && r.low().compareTo(r.high()) > 0) {
                    violations.add(new Violation(prefix + ".value",
                            "Numeric range lower bound (" + r.low() + ") exceeds upper bound (" + r.high() + ")."));
                }
            }
        } else if (value instanceof CanonicalRule.ListRefValue lv) {
            if (lv.listId() <= 0) {
                violations.add(new Violation(prefix + ".value", "A valid managed list must be selected."));
            }
        }
    }
}
