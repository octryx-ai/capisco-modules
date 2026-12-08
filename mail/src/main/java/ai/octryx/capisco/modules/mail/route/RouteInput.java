package ai.octryx.capisco.modules.mail.route;

import ai.octryx.capisco.modules.mail.parse.MailClass;
import ai.octryx.capisco.modules.mail.parse.ParsedMail;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * What routing rules look at: the receiving mailbox, the addresses the mail reached us at (delivery headers, To and
 * Cc), the sender, the text fields and the class.
 */
public record RouteInput(long accountId, List<String> aliases, String sender, String senderName, String subject,
                         String body, MailClass kind, ParsedMail mail) {

    public RouteInput {
        aliases = List.copyOf(aliases);
    }

    public static RouteInput of(long accountId, ParsedMail mail, MailClass kind) {
        LinkedHashSet<String> aliases = new LinkedHashSet<>(mail.trace().deliveredTo());
        aliases.addAll(mail.to());
        aliases.addAll(mail.cc());
        return new RouteInput(accountId, List.copyOf(aliases), mail.fromAddress(), mail.fromName(), mail.subject(),
                mail.bodyText(), kind, mail);
    }

    /** A field by rule name: subject, body, sender, sender-name or header:Name. */
    public String field(String name) {
        if (name == null) return null;
        String n = name.strip().toLowerCase(Locale.ROOT);
        return switch (n) {
            case "subject" -> subject;
            case "body" -> body;
            case "sender" -> sender;
            case "sender-name" -> senderName;
            default -> n.startsWith("header:") && mail != null ? mail.trace().header(n.substring(7).strip()) : null;
        };
    }
}
