package ai.octryx.capisco.modules.mail.parse;

/**
 * A message the parser does not read: beyond its limits (size, parts, nesting) or broken beyond repair (no
 * structure, no sender). Such mail goes to quarantine, where a person may release a degraded reading of it.
 */
public class MimeLimitException extends Exception {

    /** Why the message was not read. */
    public enum Kind { OVERSIZED, BROKEN }

    private final Kind kind;

    public MimeLimitException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
