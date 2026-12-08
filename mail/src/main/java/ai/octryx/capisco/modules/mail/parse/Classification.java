package ai.octryx.capisco.modules.mail.parse;

/** The class of a received mail and the signal that decided it, e.g. "Auto-Submitted: auto-replied". */
public record Classification(MailClass kind, String signal) {

    public String describe() {
        return kind + (signal == null ? "" : " (" + signal + ")");
    }
}
