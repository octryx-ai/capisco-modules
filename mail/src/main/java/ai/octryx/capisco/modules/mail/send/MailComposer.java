package ai.octryx.capisco.modules.mail.send;

import ai.octryx.capisco.moduleapi.messaging.ConversationGateway.PublicEntry;
import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.moduleapi.messaging.OutboundEntry;
import ai.octryx.capisco.moduleapi.messaging.ReplyContext;
import ai.octryx.capisco.modules.mail.MailSettings;
import ai.octryx.capisco.modules.mail.config.MailIdentity;
import ai.octryx.capisco.modules.mail.html.*;
import ai.octryx.capisco.modules.mail.parse.MessageIds;
import ai.octryx.capisco.modules.mail.store.*;
import ai.octryx.capisco.modules.mail.thread.ReplyTokens;
import ai.octryx.capisco.modules.mail.thread.SubjectReference;

import java.time.Clock;
import java.util.*;

/**
 * Prepares an answer in a conversation and hands it to the host, which stores it and queues it in the outbox in one
 * transaction. One Message-ID (with a reply token) is fixed here and kept over every retry; In-Reply-To names the
 * parent and References its chain plus the parent, as RFC 5322 describes.
 */
public final class MailComposer {

    static final int MAX_REFERENCES = 20;

    private final MessagingHost host;
    private final ConfigRecords identities;
    private final SignatureResolver signatures;
    private final ReplyTokens tokens;
    private final MessageIndex index;
    private final SendThrottle throttle;
    private final MailSettings settings;
    private final Clock clock;
    private final MailLayouts layouts;
    private final MailBodyRenderer renderer;
    private final BeforeSend beforeSend;

    public MailComposer(MessagingHost host, ConfigRecords identities, SignatureResolver signatures, ReplyTokens tokens,
                        MessageIndex index, SendThrottle throttle, MailSettings settings, Clock clock,
                        MailLayouts layouts, MailBodyRenderer renderer) {
        this.host = host;
        this.identities = identities;
        this.signatures = signatures;
        this.tokens = tokens;
        this.index = index;
        this.throttle = throttle;
        this.settings = settings;
        this.clock = clock;
        this.layouts = layouts;
        this.renderer = renderer;
        this.beforeSend = new BeforeSend(host);
    }

    public Map<String, Object> send(SendRequest request) {
        if (host.triggers().insideWorkspaceHook()) {
            throw new IllegalStateException("Send mail cannot run inside a synchronous workspace hook");
        }
        MailIdentity identity = MailIdentity.from(identities.require(request.identityId()));
        if (identity.workspaceId() == null) throw new IllegalArgumentException("The identity has no workspace");
        if (request.callerWorkspaceId() != null && !request.callerWorkspaceId().equals(identity.workspaceId())) {
            throw new IllegalArgumentException("The identity belongs to another workspace");
        }
        if (identity.fromAddress() == null || !identity.domainAllowed(identity.fromAddress())
                || !identity.domainAllowed(identity.replyTo())) {
            throw new IllegalArgumentException("The identity's addresses are outside its allowed domains");
        }
        long workspace = identity.workspaceId();
        ReplyContext context = host.conversations().replyContext(workspace, request.conversation())
                .orElseThrow(() -> new IllegalArgumentException("No such conversation in the identity's workspace"));
        String reference = context.conversationReference();
        Set<String> own = ownAddresses();
        List<String> wanted = new ArrayList<>(request.to().isEmpty() ? context.externalParticipants() : request.to());
        wanted.addAll(request.cc());
        List<String> recipients = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (String raw : wanted) {
            String address = raw.strip().toLowerCase(Locale.ROOT);
            if (!address.matches("[^@\\s<>,;]+@[^@\\s<>,;]+\\.[^@\\s<>,;]+")) {
                throw new IllegalArgumentException("Not an address: " + raw);
            }
            String refusal = own.contains(address) ? "one of our own mailboxes"
                    : request.automatic() ? throttle.refusal(identity.id(), address) : null;
            if (refusal != null) skipped.add(address + " (" + refusal + ")");
            else if (!recipients.contains(address)) recipients.add(address);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("conversation", reference);
        result.put("skipped", skipped);
        if (recipients.isEmpty()) {
            result.put("success", true);
            result.put("sent", false);
            return result;
        }
        PublicEntry parent = parent(context, request.parentEntryId());
        String parentId = parent == null ? null : parent.externalId();
        List<String> chain = parentId == null ? List.of()
                : MessageIds.chain(index.referencesOf(workspace, parentId), parentId, MAX_REFERENCES);
        String subject = request.subject() == null || request.subject().isBlank()
                ? SubjectReference.answer(context.subject(), reference, identity.subjectReference())
                : SubjectReference.withReference(request.subject(), reference, identity.subjectReference());
        SignatureResolver.Resolved signature = signatures.resolve(identity, workspace, request.username(),
                request.signature(), reference);
        Map<String, String> values = signatures.values(identity, request.username(), reference);
        recordFields(workspace, reference).forEach((k, v) -> values.put("record." + k, v));
        String message = Placeholders.render(request.text(), values).text();
        boolean rich = richFormat(request.format());
        MailLayout layout = rich ? layouts.resolve(identity, request.layout()) : null;
        var changes = beforeSend.run(workspace, Map.of("conversation", reference, "identity", identity.id(),
                "subject", subject, "recipients", List.copyOf(recipients), "message", message));
        values.putAll(changes.variables());
        String signatureHtml = renderer.signature(signature.template(), values);
        MailBodyRenderer.Body body = rich
                ? renderer.render(layout, changes.html("<div>" + MailText.literal(message) + "</div>"),
                        signatureHtml, values, false)
                : new MailBodyRenderer.Body(textOnly(changes.plain(message, renderer),
                        renderer.plainSignature(signatureHtml)), null, null);
        String messageId = tokens.messageId(reference, domain(identity));
        List<String> cc = request.cc().stream().map(a -> a.strip().toLowerCase(Locale.ROOT)).filter(recipients::contains).toList();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("identity", identity.id());
        payload.put("messageId", messageId);
        payload.put("inReplyTo", parentId);
        payload.put("references", chain);
        payload.put("to", recipients.stream().filter(r -> !cc.contains(r)).toList());
        payload.put("cc", cc);
        payload.put("automatic", request.automatic());
        if (body.html() != null) payload.put("html", body.html());
        if (body.inlineLogoId() != null) payload.put("inlineLogo", body.inlineLogoId());
        OutboundEntry.Sent sent = host.conversations().appendOutbound(new OutboundEntry("mail", workspace, reference,
                parent == null ? null : parent.entryId(), identity.fromName(), identity.fromAddress(), recipients, subject,
                body.text(), body.html(), messageId, payload, request.attachments(), request.username()));
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("reference", sent.conversationReference());
        facts.put("workspaceId", workspace);
        facts.put("recipients", recipients);
        facts.put("outboxId", sent.outboxId());
        facts.put("identity", identity.id());
        facts.put("at", clock.instant().toString());
        index.putSent(messageId, context.tenantId(), "QUEUED", facts);
        if (request.automatic()) recipients.forEach(r -> throttle.sent(identity.id(), r));
        result.put("success", true);
        result.put("sent", true);
        result.put("entryId", sent.entryId());
        result.put("outboxId", sent.outboxId());
        result.put("messageId", messageId);
        result.put("recipients", recipients);
        result.put("signature", signature.source());
        return result;
    }

    private static boolean richFormat(String format) {
        if ("html+text".equals(format)) return true;
        if (format == null || format.isBlank() || "text".equals(format)) return false;
        throw new IllegalArgumentException("Unknown mail format");
    }

    private static String textOnly(String message, String signature) {
        return signature.isBlank() ? message : message.stripTrailing() + "\n\n-- \n" + signature;
    }

    /** The fields of the conversation's record as the sender may read them; empty on a host without them. */
    private Map<String, String> recordFields(long workspace, String reference) {
        try {
            return host.conversations().recordFields(workspace, reference);
        } catch (RuntimeException unavailable) {
            return Map.of();
        }
    }

    /** The chosen parent, or the latest received public message. */
    private static PublicEntry parent(ReplyContext context, String parentEntryId) {
        List<PublicEntry> history = context.history();
        if (parentEntryId != null && !parentEntryId.isBlank()) {
            return history.stream().filter(e -> e.entryId().equals(parentEntryId.strip())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("The parent entry is not a public entry here"));
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            if ("in".equals(history.get(i).kind())) return history.get(i);
        }
        return history.isEmpty() ? null : history.getLast();
    }

    private Set<String> ownAddresses() {
        Set<String> out = new HashSet<>();
        identities.all().stream().map(MailIdentity::from).forEach(i -> {
            if (i.fromAddress() != null) out.add(i.fromAddress());
            if (i.replyTo() != null) out.add(i.replyTo());
        });
        return out;
    }

    private String domain(MailIdentity identity) {
        if (settings.messageIdDomain() != null) return settings.messageIdDomain();
        return identity.fromAddress().substring(identity.fromAddress().indexOf('@') + 1);
    }
}
