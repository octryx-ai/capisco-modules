package ai.octryx.capisco.modules.mail.thread;

import java.util.List;

/**
 * Where a received mail goes and why: into a conversation, the review queue, nowhere (automatic mail from an
 * outsider), or unmatched, which routing decides. {@code rule} names the match that decided, {@code accountId} the
 * mailbox scope it was found in, and {@code candidates} what was found.
 */
public record ThreadDecision(Outcome outcome, String reference, String rule, String reason, List<String> candidates,
                             Long accountId) {

    public enum Outcome { INTO, UNMATCHED, REVIEW, IGNORE }

    public ThreadDecision {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }

    public ThreadDecision(Outcome outcome, String reference, String rule, String reason, List<String> candidates) {
        this(outcome, reference, rule, reason, candidates, null);
    }

    public String describe() {
        return outcome + (reference == null ? "" : " " + reference) + (rule == null ? "" : " by " + rule)
                + (reason == null ? "" : ": " + reason);
    }
}
