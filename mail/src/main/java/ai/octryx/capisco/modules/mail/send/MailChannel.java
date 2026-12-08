package ai.octryx.capisco.modules.mail.send;

import ai.octryx.capisco.moduleapi.channel.DeliveryReport;
import ai.octryx.capisco.moduleapi.channel.MessageChannel;
import ai.octryx.capisco.moduleapi.channel.OutboundMessage;
import ai.octryx.capisco.moduleapi.channel.RecipientStatus;
import ai.octryx.capisco.moduleapi.messaging.FileContent;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.config.MailIdentity;
import ai.octryx.capisco.modules.mail.config.SmtpProfile;
import ai.octryx.capisco.modules.mail.store.Diagnostics;
import ai.octryx.capisco.modules.mail.store.Values;
import jakarta.mail.Session;

import java.util.*;

/**
 * Outbox channel {@code mail}: sends a queued mail with its identity's SMTP profile (or the test transport) and
 * reports per recipient. The Message-ID comes from the queued payload, so every retry sends the same message.
 */
public final class MailChannel implements MessageChannel {

    private final MailModule module;

    public MailChannel(MailModule module) {
        this.module = module;
    }

    @Override public String id() { return "mail"; }

    @Override public String label() { return "mail.channel.label"; }

    @Override
    public DeliveryReport send(OutboundMessage message) {
        Map<String, Object> core = message.payload();
        if (!(core.get("channelPayload") instanceof Map<?, ?> raw)) {
            return DeliveryReport.all(message.recipients(), RecipientStatus.REJECTED,
                    "mail needs an identity: send it with the Send mail node");
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        raw.forEach((k, v) -> extra.put(String.valueOf(k), v));
        String messageId = Values.text(extra, "messageId");
        try {
            MailIdentity identity = MailIdentity.from(module.identities().require(Values.text(extra, "identity")));
            SmtpProfile profile = SmtpProfile.from(module.profiles().require(identity.profileId()));
            Long workspace = Values.optionalLong(extra, "workspaceId");
            List<FileContent> files = new ArrayList<>();
            for (String fileId : Values.strings(extra, "attachments")) {
                files.add(module.host().conversations().attachment(workspace == null ? -1 : workspace, fileId)
                        .orElseThrow(() -> new IllegalStateException("An attachment cannot be read: " + fileId)));
            }
            List<String> open = message.recipients();
            List<String> cc = Values.strings(extra, "cc").stream().filter(open::contains).toList();
            List<String> to = open.stream().filter(r -> !cc.contains(r)).toList();
            String logoId = Values.text(extra, "inlineLogo");
            FileContent logo = logoId == null ? null
                    : module.bodyRenderer().inlineLogo(workspace == null ? -1 : workspace, logoId);
            MimeComposer.Draft draft = new MimeComposer.Draft(identity, messageId, to, cc, Values.text(core, "subject"),
                    Values.text(core, "bodyText"), Values.text(extra, "html", Values.text(core, "bodyHtml")), Values.text(extra, "inReplyTo"),
                    Values.strings(extra, "references"), Values.flag(extra, "automatic", false), files, logo);
            DeliveryReport report;
            if (profile.testTransport()) {
                module.testTransport().keep(MimeComposer.compose(Session.getInstance(new Properties()), draft), open,
                        message.attempt());
                report = DeliveryReport.all(open, RecipientStatus.ACCEPTED, "kept by the test transport");
            } else {
                report = module.smtp().send(profile.server(), identity.fromAddress(),
                        session -> MimeComposer.compose(session, draft), open);
            }
            record(message, messageId, report);
            return report;
        } catch (Exception e) {
            DeliveryReport failed = DeliveryReport.all(message.recipients(), RecipientStatus.DEFERRED,
                    "not sent: " + e.getMessage());
            record(message, messageId, failed);
            return failed;
        }
    }

    private void record(OutboundMessage message, String messageId, DeliveryReport report) {
        StringJoiner lines = new StringJoiner("; ");
        report.recipients().forEach(r -> lines.add(r.address() + " " + r.status() + (r.detail() == null ? "" : " " + r.detail())));
        module.diagnostics().record(Diagnostics.Kind.SEND, null, Values.text(message.payload(), "subject"), messageId,
                "attempt " + message.attempt(), lines.toString());
    }
}
