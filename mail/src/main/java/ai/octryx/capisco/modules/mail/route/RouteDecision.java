package ai.octryx.capisco.modules.mail.route;

import java.util.List;

/**
 * Where routing sends a mail that answers nothing known: into a new conversation of a target mailbox, to review, or
 * nowhere. It names the rule and its version (none for the default), the reason, and what simulated rules would do.
 */
public record RouteDecision(Outcome outcome, Long targetAccount, String ruleId, String ruleName, int ruleVersion,
                            String reason, List<String> simulated) {

    public enum Outcome { PLACE, REVIEW, IGNORE }

    public RouteDecision {
        simulated = simulated == null ? List.of() : List.copyOf(simulated);
    }

    public String describe() {
        return describe(id -> "mailbox " + id);
    }

    /** The decision in words, naming the target mailbox with {@code names}. */
    public String describe(java.util.function.LongFunction<String> names) {
        String by = ruleId == null ? "default" : "rule '" + ruleName + "' (" + ruleId + ", version " + ruleVersion + ")";
        String where = outcome == Outcome.PLACE ? "new conversation in " + names.apply(targetAccount)
                : outcome == Outcome.REVIEW ? "review" : "ignored";
        String sim = simulated.isEmpty() ? "" : "; simulated: " + String.join("; ", simulated);
        return where + " by " + by + (reason == null ? "" : ": " + reason) + sim;
    }
}
