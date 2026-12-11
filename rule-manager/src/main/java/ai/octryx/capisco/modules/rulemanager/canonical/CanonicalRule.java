package ai.octryx.capisco.modules.rulemanager.canonical;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.math.BigDecimal;
import java.util.List;

/**
 * Canonical, storage-independent representation of a decision rule.
 *
 * <p>Compatible with {@code canonical-rule-engine} v1 semantics: rules are evaluated
 * in order, conditions are AND-ed within a rule (with optional single-variable AND/OR
 * composites), the first matching rule applies its actions, and scores accumulate
 * across all matching rules within configured bounds.
 */
public record CanonicalRule(
        String name,
        String description,
        Integer number,
        Boolean active,
        Boolean defaultRule,
        Boolean pinned,
        List<CanonicalCondition> conditions,
        List<CanonicalAction> actions,
        List<CanonicalScore> scores,
        String reviewBy,
        String group,
        Boolean shadowOnly,
        String externalRef) {

    public CanonicalRule {
        active = active == null ? Boolean.TRUE : active;
        defaultRule = defaultRule == null ? Boolean.FALSE : defaultRule;
        pinned = pinned == null ? Boolean.FALSE : pinned;
        conditions = conditions == null ? List.of() : List.copyOf(conditions);
        actions = actions == null ? List.of() : List.copyOf(actions);
        scores = scores == null ? List.of() : List.copyOf(scores);
        reviewBy = reviewBy == null || reviewBy.isBlank() ? null : reviewBy.trim();
        group = group == null || group.isBlank() ? null : group.trim();
        shadowOnly = shadowOnly == null ? Boolean.FALSE : shadowOnly;
        externalRef = externalRef == null || externalRef.isBlank() ? null : externalRef.trim();
    }

    /** Convenience constructor for callers without reviewBy, group, shadowOnly, or externalRef. */
    public CanonicalRule(String name, String description, Integer number,
                         Boolean active, Boolean defaultRule, Boolean pinned,
                         List<CanonicalCondition> conditions,
                         List<CanonicalAction> actions,
                         List<CanonicalScore> scores) {
        this(name, description, number, active, defaultRule, pinned, conditions, actions, scores, null, null, Boolean.FALSE, null);
    }

    /** Convenience constructor for callers with reviewBy only. */
    public CanonicalRule(String name, String description, Integer number,
                         Boolean active, Boolean defaultRule, Boolean pinned,
                         List<CanonicalCondition> conditions,
                         List<CanonicalAction> actions,
                         List<CanonicalScore> scores,
                         String reviewBy) {
        this(name, description, number, active, defaultRule, pinned, conditions, actions, scores, reviewBy, null, Boolean.FALSE, null);
    }

    /** Convenience constructor for callers with reviewBy and group. */
    public CanonicalRule(String name, String description, Integer number,
                         Boolean active, Boolean defaultRule, Boolean pinned,
                         List<CanonicalCondition> conditions,
                         List<CanonicalAction> actions,
                         List<CanonicalScore> scores,
                         String reviewBy,
                         String group) {
        this(name, description, number, active, defaultRule, pinned, conditions, actions, scores, reviewBy, group, Boolean.FALSE, null);
    }

    /** Contract reference to a template variable by technical name. */
    public record VariableRef(String techName, String type, Long listId) {}

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = NumberValue.class, name = "number"),
            @JsonSubTypes.Type(value = TextValue.class, name = "text"),
            @JsonSubTypes.Type(value = EntryValue.class, name = "entry"),
            @JsonSubTypes.Type(value = ListRefValue.class, name = "listRef"),
            @JsonSubTypes.Type(value = CompositeValue.class, name = "composite")
    })
    public sealed interface Value permits NumberValue, TextValue, EntryValue, ListRefValue, CompositeValue {}

    public record NumberValue(List<Range> ranges) implements Value {
        public NumberValue {
            ranges = ranges == null ? List.of() : List.copyOf(ranges);
        }

        public record Range(BigDecimal low, BigDecimal high) {}
    }

    public record TextValue(List<String> values) implements Value {
        public TextValue {
            values = values == null ? List.of() : List.copyOf(values);
        }
    }

    public record EntryValue(Boolean option, List<Entry> entries) implements Value {
        public EntryValue {
            option = option == null ? Boolean.FALSE : option;
            entries = entries == null ? List.of() : List.copyOf(entries);
        }

        public record Entry(Long listId, String techValue) {}
    }

    /** Reference to a managed value list (evaluated by membership without copying entries into the rule). */
    public record ListRefValue(long listId, String listName) implements Value {}

    /** Multiple tests on the same variable combined with AND ({@code all = true}) or OR ({@code all = false}). */
    public record CompositeValue(Boolean all, List<Term> terms) implements Value {
        public CompositeValue {
            all = all == null ? Boolean.TRUE : all;
            terms = terms == null ? List.of() : List.copyOf(terms);
        }

        public record Term(String operator, Value value) {}
    }

    public record CanonicalCondition(
            VariableRef variable,
            String operator,
            Boolean matchesWhenAbsent,
            Value value) {
        public CanonicalCondition {
            matchesWhenAbsent = matchesWhenAbsent == null ? Boolean.FALSE : matchesWhenAbsent;
        }
    }

    public record CanonicalAction(VariableRef variable, Value value) {}

    public record CanonicalScore(VariableRef variable, BigDecimal score) {}
}
