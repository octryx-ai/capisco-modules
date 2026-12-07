package ai.octryx.capisco.modules.mail.thread;

import java.util.List;

/**
 * Where a received mail goes and why: into a conversation, a new one, the review queue, or nowhere (automatic mail
 * without a match). {@code rule} names the match that decided; {@code candidates} are what was found.
 */
public record ThreadDecision(Outcome outcome, String reference, String rule, String reason, List<String> candidates) {

    public enum Outcome { INTO, NEW, REVIEW, IGNORE }

    public ThreadDecision {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }

    public String describe() {
        return outcome + (reference == null ? "" : " " + reference) + (rule == null ? "" : " by " + rule)
                + (reason == null ? "" : ": " + reason);
    }
}
