package ai.octryx.capisco.modules.mail.thread;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The conversation reference in a subject, written as {@code [C-7KQ2M4XD]}: only this bracketed, opaque form counts,
 * and only as the last way to find a conversation. Answers get one "Re:" and the reference at most once.
 */
public final class SubjectReference {

    private static final Pattern REFERENCE = Pattern.compile("\\[([A-Z][A-Z0-9]{0,9}-[A-Z0-9]{4,20})]");
    private static final Pattern REPLY_PREFIX = Pattern.compile("^(?i)((re|aw|sv|antw|fwd?|wg)\\s*(\\[\\d+])?\\s*:\\s*)+");

    private SubjectReference() {
    }

    public static Optional<String> find(String subject) {
        if (subject == null) return Optional.empty();
        Matcher m = REFERENCE.matcher(subject);
        String last = null;
        while (m.find()) last = m.group(1);
        return Optional.ofNullable(last);
    }

    /** "Re: " plus the subject without earlier reply prefixes, with the reference added when asked and missing. */
    public static String answer(String original, String reference, boolean withReference) {
        String base = original == null ? "" : REPLY_PREFIX.matcher(original.strip()).replaceFirst("").strip();
        String subject = "Re: " + base;
        if (withReference && reference != null && !subject.contains("[" + reference + "]")) {
            subject = subject + " [" + reference + "]";
        }
        return subject.strip();
    }

    /** A subject with the reference added when asked and missing. */
    public static String withReference(String subject, String reference, boolean withReference) {
        String base = subject == null ? "" : subject.strip();
        if (!withReference || reference == null || base.contains("[" + reference + "]")) return base;
        return (base + " [" + reference + "]").strip();
    }
}
