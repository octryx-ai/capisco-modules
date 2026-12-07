package ai.octryx.capisco.modules.mail.parse;

import java.util.Locale;
import java.util.Set;

/**
 * Classifies a received message before threading (RFC 3834, RFC 3464): delivery reports first, then mail marked
 * as automatically submitted or sent by a mailer daemon, then list and bulk mail.
 */
public final class MailClassifier {

    private static final Set<String> AUTOMATIC_PRECEDENCE = Set.of("auto_reply", "auto-reply");
    private static final Set<String> BULK_PRECEDENCE = Set.of("bulk", "junk", "list");
    private static final Set<String> DAEMONS = Set.of("mailer-daemon", "postmaster", "mail-daemon");

    private MailClassifier() {
    }

    public static MailClass classify(ParsedMail mail) {
        if (mail.deliveryReport() != null) return MailClass.DELIVERY_REPORT;
        String submitted = lower(mail.signal("auto-submitted"));
        if (submitted != null && !submitted.startsWith("no")) return MailClass.AUTOMATIC;
        if (mail.signal("x-autoreply") != null || mail.signal("x-autorespond") != null) return MailClass.AUTOMATIC;
        String precedence = lower(mail.signal("precedence"));
        if (precedence != null && AUTOMATIC_PRECEDENCE.contains(precedence)) return MailClass.AUTOMATIC;
        if ("<>".equals(mail.returnPath()) || daemon(mail.fromAddress())) return MailClass.AUTOMATIC;
        if (precedence != null && BULK_PRECEDENCE.contains(precedence)) return MailClass.BULK;
        if (mail.signal("list-id") != null || mail.signal("list-unsubscribe") != null) return MailClass.BULK;
        return MailClass.PERSONAL;
    }

    private static boolean daemon(String address) {
        if (address == null) return false;
        int at = address.indexOf('@');
        return at > 0 && DAEMONS.contains(address.substring(0, at).toLowerCase(Locale.ROOT));
    }

    private static String lower(String value) {
        return value == null ? null : value.strip().toLowerCase(Locale.ROOT);
    }
}
