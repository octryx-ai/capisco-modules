package ai.octryx.capisco.modules.mail.parse;

import java.util.Locale;
import java.util.Set;

/**
 * Classifies a received message before threading (RFC 3834, RFC 3464, RFC 2369, RFC 2919): delivery reports first,
 * then read receipts and automatic answers, mail from a mailer daemon, then mailing list and bulk mail.
 */
public final class MailClassifier {

    private static final Set<String> REPLY_PRECEDENCE = Set.of("auto_reply", "auto-reply");
    private static final Set<String> BULK_PRECEDENCE = Set.of("bulk", "junk");
    private static final Set<String> DAEMONS = Set.of("mailer-daemon", "postmaster", "mail-daemon");

    private MailClassifier() {
    }

    public static MailClass classify(ParsedMail mail) {
        return explain(mail).kind();
    }

    public static Classification explain(ParsedMail mail) {
        if (mail.deliveryReport() != null) return new Classification(MailClass.DELIVERY_REPORT, "delivery status report");
        if ("disposition-notification".equals(lower(mail.signal("report-type")))) {
            return new Classification(MailClass.AUTOMATIC, "read receipt");
        }
        String submitted = lower(mail.signal("auto-submitted"));
        if (submitted != null && !submitted.startsWith("no")) {
            MailClass kind = submitted.startsWith("auto-replied") ? MailClass.AUTO_REPLY : MailClass.AUTOMATIC;
            return new Classification(kind, "Auto-Submitted: " + submitted);
        }
        if (mail.signal("x-autoreply") != null) return new Classification(MailClass.AUTO_REPLY, "X-Autoreply");
        if (mail.signal("x-autorespond") != null) return new Classification(MailClass.AUTO_REPLY, "X-Autorespond");
        String precedence = lower(mail.signal("precedence"));
        if (precedence != null && REPLY_PRECEDENCE.contains(precedence)) {
            return new Classification(MailClass.AUTO_REPLY, "Precedence: " + precedence);
        }
        if ("<>".equals(mail.returnPath())) return new Classification(MailClass.AUTOMATIC, "empty return path");
        if (daemon(mail.fromAddress())) return new Classification(MailClass.AUTOMATIC, "sent by a mailer daemon");
        if (mail.signal("list-id") != null) return new Classification(MailClass.LIST, "List-Id");
        if (mail.signal("list-post") != null) return new Classification(MailClass.LIST, "List-Post");
        if ("list".equals(precedence)) return new Classification(MailClass.LIST, "Precedence: list");
        if (precedence != null && BULK_PRECEDENCE.contains(precedence)) {
            return new Classification(MailClass.BULK, "Precedence: " + precedence);
        }
        if (mail.signal("list-unsubscribe") != null) return new Classification(MailClass.BULK, "List-Unsubscribe");
        return new Classification(MailClass.PERSONAL, null);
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
