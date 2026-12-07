package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.admin.ActionResult;
import ai.octryx.capisco.moduleapi.channel.RecipientStatus;
import ai.octryx.capisco.moduleapi.messaging.FileContent;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.config.MailIdentity;
import ai.octryx.capisco.modules.mail.config.SmtpProfile;
import ai.octryx.capisco.modules.mail.send.MimeComposer;
import ai.octryx.capisco.modules.mail.store.Diagnostics;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;

import java.util.List;
import java.util.Properties;
import java.util.UUID;

final class TestMailSender {

    private TestMailSender() {
    }

    static ActionResult send(MailModule module, SmtpProfile profile, MailIdentity identity, String recipient,
                             String subject, String text, String html, FileContent inlineLogo) throws Exception {
        var address = new InternetAddress(recipient, true);
        address.validate();
        if (address.isGroup() || !recipient.equals(address.getAddress())) {
            throw new IllegalArgumentException("Enter a single email address");
        }
        if (!identity.domainAllowed(identity.fromAddress()) || !identity.domainAllowed(identity.replyTo())) {
            throw new IllegalArgumentException("The identity's addresses are outside its allowed domains");
        }
        String domain = identity.fromAddress().substring(identity.fromAddress().indexOf('@') + 1);
        String messageId = "<test." + UUID.randomUUID() + "@" + domain + ">";
        var recipients = List.of(recipient);
        var draft = new MimeComposer.Draft(identity, messageId, recipients, List.of(), subject, text, html,
                null, List.of(), true, List.of(), inlineLogo);
        if (profile.testTransport()) {
            module.testTransport().keep(MimeComposer.compose(Session.getInstance(new Properties()), draft), recipients, 1);
            return ActionResult.done("Kept by the test transport");
        }
        var report = module.smtp().send(profile.server(), identity.fromAddress(),
                session -> MimeComposer.compose(session, draft), recipients);
        var line = report.recipients().getFirst();
        module.diagnostics().record(Diagnostics.Kind.SEND, null, subject, messageId, line.status().name(), line.detail());
        boolean ok = line.status() == RecipientStatus.ACCEPTED;
        return new ActionResult(ok, line.status() + ": " + line.detail(), null, null, List.of());
    }
}
