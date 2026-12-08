package ai.octryx.capisco.modules.mail.intake;

import ai.octryx.capisco.moduleapi.messaging.AppendResult;
import ai.octryx.capisco.moduleapi.messaging.InboundEntry;
import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.modules.mail.parse.MailClass;
import ai.octryx.capisco.modules.mail.parse.ParsedMail;
import ai.octryx.capisco.modules.mail.store.MessageIndex;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Hands a placed mail to the conversation store within one mailbox scope (the receiving mailbox or a routing
 * target), remembers its id, notes decisions in the history and starts the "mail received" workflows. The trigger
 * fires after the store's transaction committed and with the delivery as idempotency key.
 */
public final class MailPlacement {

    public static final String CHANNEL = "mail";
    public static final String TRIGGER = "mail.received";

    private final MessagingHost host;
    private final MessageIndex index;
    private final Mailboxes mailboxes;

    public MailPlacement(MessagingHost host, MessageIndex index, Mailboxes mailboxes) {
        this.host = host;
        this.index = index;
        this.mailboxes = mailboxes;
    }

    /** Appends into the given conversation of the scope, or a new one there when {@code reference} is null. */
    public AppendResult append(Mailbox mailbox, long scope, ParsedMail mail, String messageId, String reference,
                               String intakeKey) {
        InboundEntry.Placement placement = reference == null ? InboundEntry.Placement.NEW : InboundEntry.Placement.INTO;
        AppendResult result = host.conversations().appendInbound(new InboundEntry(CHANNEL, scope, messageId,
                mail.answeredIds(), reference, mail.fromAddress(), mail.fromName(), mail.to(), mail.cc(), mail.subject(),
                mail.bodyText(), mail.bodyHtml(), placement, mail.attachments()));
        remember(mailbox, scope, mail, messageId, result, intakeKey);
        return result;
    }

    /** Indexes an appended mail: fingerprint for duplicates, and its reference chain for answers. */
    public void remember(Mailbox mailbox, long scope, ParsedMail mail, String messageId, AppendResult result,
                         String intakeKey) {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("sha256", mail.sha256());
        facts.put("fingerprint", mail.trace().fingerprint());
        facts.put("reference", result.conversationReference());
        facts.put("entryId", result.entryId());
        facts.put("intake", intakeKey);
        facts.put("account", mailbox.accountId());
        facts.put("scope", scope);
        index.putReceived(mailbox.tenantId(), messageId, facts);
        Long workspace = scope == mailbox.accountId() ? mailbox.workspaceId()
                : mailboxes.account(scope).map(a -> a.workspaceId()).orElse(null);
        if (workspace != null) index.putChain(workspace, messageId, mail.answeredIds());
    }

    public String mailboxName(long accountId) {
        return mailboxes.name(accountId);
    }

    /** Whether the conversation is in the scope. */
    public boolean holds(long scope, String reference) {
        return host.conversations().resolveReference(scope, reference).isPresent();
    }

    /** Writes an internal event into the conversation; a failure here never undoes the placement. */
    public void note(long scope, String reference, String type, String text) {
        try {
            host.conversations().recordEvent(scope, reference, type, text);
        } catch (RuntimeException e) {
            // the entry is placed; the note is only history
        }
    }

    /** Starts the subscribed workflows of the scope for personal mail only; automatic mail never answers or reopens. */
    public int fire(long scope, ParsedMail mail, MailClass kind, String messageId, AppendResult result,
                    String intakeKey) {
        if (kind != MailClass.PERSONAL) return 0;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("conversation", result.conversationReference());
        payload.put("entryId", result.entryId());
        payload.put("from", mail.fromAddress());
        payload.put("fromName", mail.fromName());
        payload.put("subject", mail.subject());
        payload.put("messageId", messageId);
        payload.put("newConversation", result.createdConversation());
        payload.put("attachments", result.attachmentIds());
        return host.triggers().fire(TRIGGER, scope, payload, "mail:" + intakeKey);
    }
}
