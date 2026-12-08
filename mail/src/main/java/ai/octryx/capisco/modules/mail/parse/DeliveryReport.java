package ai.octryx.capisco.modules.mail.parse;

import java.util.List;
import java.util.Locale;

/**
 * A delivery status notification (RFC 3464): the id of the message it reports on, the envelope id if any, and one
 * line per recipient with action, status code and diagnostic.
 */
public record DeliveryReport(String originalMessageId, String envelopeId, List<Recipient> recipients) {

    public DeliveryReport {
        recipients = List.copyOf(recipients);
    }

    /** One recipient's fate: {@code failed}, {@code delayed}, {@code delivered}, {@code relayed} or {@code expanded}. */
    public record Recipient(String address, String action, String status, String diagnostic) {

        public boolean failed() {
            return "failed".equals(action);
        }

        /** Temporary (delayed, or a 4.x.x status) as opposed to final. */
        public boolean temporary() {
            return "delayed".equals(action) || (status != null && status.startsWith("4"));
        }

        static String clean(String address) {
            if (address == null) return null;
            String value = address.strip();
            int semicolon = value.indexOf(';');
            if (semicolon >= 0) value = value.substring(semicolon + 1).strip();
            if (value.startsWith("<") && value.endsWith(">")) value = value.substring(1, value.length() - 1);
            return value.toLowerCase(Locale.ROOT);
        }
    }
}
