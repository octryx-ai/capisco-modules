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
 * Hands a placed mail to the conversation store, remembers its id, and then starts the "mail received" workflows.
 * The trigger fires after the store's transaction committed and with the delivery as idempotency key.
 */
public final class MailPlacement {

    public static final String CHANNEL = "mail";
    public static final String TRIGGER = "mail.received";

    private final MessagingHost host;
    private final MessageIndex index;

    public MailPlacement(MessagingHost host, MessageIndex index) {
        this.host = host;
        this.index = index;
    }

    /** Appends into the given conversation, or a new one when {@code reference} is null. */
    public AppendResult append(Mailbox mailbox, ParsedMail mail, String messageId, String reference, String intakeKey) {
        InboundEntry.Placement placement = reference == null ? InboundEntry.Placement.NEW : InboundEntry.Placement.INTO;
        AppendResult result = host.conversations().appendInbound(new InboundEntry(CHANNEL, mailbox.accountId(), messageId,
                mail.answeredIds(), reference, mail.fromAddress(), mail.fromName(), mail.to(), mail.cc(), mail.subject(),
                mail.bodyText(), mail.bodyHtml(), placement, mail.attachments()));
        remember(mailbox, mail, messageId, result, intakeKey);
        return result;
    }

    /** Indexes an appended mail: content hash for duplicates, and its reference chain for answers. */
    public void remember(Mailbox mailbox, ParsedMail mail, String messageId, AppendResult result, String intakeKey) {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("sha256", mail.sha256());
        facts.put("reference", result.conversationReference());
        facts.put("entryId", result.entryId());
        facts.put("intake", intakeKey);
        index.putReceived(mailbox.accountId(), mailbox.tenantId(), messageId, facts);
        if (mailbox.workspaceId() != null) index.putChain(mailbox.workspaceId(), messageId, mail.answeredIds());
    }

    /** Starts the subscribed workflows for personal mail only; automatic mail never answers or reopens. */
    public int fire(Mailbox mailbox, ParsedMail mail, MailClass kind, String messageId, AppendResult result,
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
        return host.triggers().fire(TRIGGER, mailbox.accountId(), payload, "mail:" + intakeKey);
    }
}
