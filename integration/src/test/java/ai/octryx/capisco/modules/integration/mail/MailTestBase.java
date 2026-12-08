package ai.octryx.capisco.modules.integration.mail;

import ai.octryx.capisco.conversation.access.ConversationViewer;
import ai.octryx.capisco.conversation.model.ConversationEntry;
import ai.octryx.capisco.conversation.service.ConversationStore;
import ai.octryx.capisco.messaging.MessageChannels;
import ai.octryx.capisco.messaging.inbound.InboundAccountRepository;
import ai.octryx.capisco.messaging.inbound.InboundAdapters;
import ai.octryx.capisco.messaging.sections.ModuleAdminSections;
import ai.octryx.capisco.moduleapi.admin.AdminCaller;
import ai.octryx.capisco.moduleapi.inbound.InboundAdapter;
import ai.octryx.capisco.moduleapi.inbound.PollOutcome;
import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.outbox.OutboxWorker;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.MimeMessage;
import ai.octryx.capisco.modules.mail.store.MailCollections;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * A GreenMail server on loopback for every test, the core services of {@link MailCoreConfig}, and helpers: send
 * a raw customer mail, poll the support mailbox, run the outbox, read a conversation as its team.
 */
@SpringJUnitConfig(MailCoreConfig.class)
@TestPropertySource(properties = {"app.messaging.mail.plain-hosts=127.0.0.1", "app.messaging.mail.timeout-seconds=10"})
abstract class MailTestBase {

    @Autowired MessagingHost host;
    @Autowired InboundAdapters adapters;
    @Autowired MessageChannels channels;
    @Autowired ModuleAdminSections sections;
    @Autowired OutboxWorker outbox;
    @Autowired ConversationStore store;
    @Autowired InboundAccountRepository accounts;
    @Autowired MailCoreConfig.RecordedTriggers triggers;

    GreenMail mail;
    final AdminCaller admin = new AdminCaller("root", true, "http://localhost:3000");

    @BeforeEach
    void startServer() {
        mail = new GreenMail(new ServerSetup[]{new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP),
                new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_IMAP)});
        mail.start();
        mail.setUser("support@team.test", "support", "s3cret");
        mail.setUser("customer@example.test", "customer", "c");
        triggers.fired.clear();
        triggers.hooks.clear();
        forgetReceivedMail();
    }

    /** Every test reuses the same fixture mails in tenant 1, so the tenant-wide duplicate index starts empty. */
    private void forgetReceivedMail() {
        for (String collection : List.of(MailCollections.MESSAGES, MailCollections.LOOP)) {
            List<ModuleRecords.StoredRecord> left;
            while (!(left = host.records().list(collection, null, 500)).isEmpty()) {
                left.forEach(r -> host.records().delete(collection, r.key()));
            }
        }
    }

    /** Sends what the test queued while its server still runs, so the next test starts with an empty outbox. */
    @AfterEach
    void stopServer() {
        outbox.runOnce();
        mail.stop();
    }

    MailModule module() {
        return MailModule.of(host);
    }

    InboundAdapter imap() {
        return adapters.find("imap").orElseThrow(() -> new AssertionError("the module's imap adapter was not discovered"));
    }

    TestMailbox mailbox(long workspace, String folder) {
        return new TestMailbox(accounts, 1L, workspace, Map.of("host", "127.0.0.1",
                "port", String.valueOf(mail.getImap().getPort()), "security", "none", "username", "support",
                "auth", "password", "password", "s3cret", "folder", folder, "afterIntake", "keep"));
    }

    PollOutcome poll(TestMailbox box) throws Exception {
        try (var session = imap().open(box)) {
            return session.poll();
        }
    }

    /** Sends a raw RFC 5322 text (LF line ends allowed) through GreenMail's SMTP to its recipients. */
    void deliver(String raw, String... to) throws Exception {
        Session session = Session.getInstance(new Properties());
        MimeMessage message = new MimeMessage(session, new ByteArrayInputStream(raw.replace("\n", "\r\n")
                .getBytes(StandardCharsets.UTF_8))) {
            @Override protected void updateMessageID() { }
        };
        var props = new Properties();
        props.put("mail.smtp.host", "127.0.0.1");
        props.put("mail.smtp.port", String.valueOf(mail.getSmtp().getPort()));
        Transport transport = Session.getInstance(props).getTransport("smtp");
        transport.connect();
        transport.sendMessage(message, Arrays.stream(to).map(a -> {
            try {
                return new jakarta.mail.internet.InternetAddress(a);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).toArray(jakarta.mail.Address[]::new));
        transport.close();
    }

    /** What reached a mailbox's INBOX in GreenMail. */
    List<MimeMessage> inbox(String address) throws Exception {
        List<MimeMessage> out = new ArrayList<>();
        for (MimeMessage m : mail.getReceivedMessages()) {
            for (var r : m.getAllRecipients()) if (r.toString().contains(address)) out.add(m);
        }
        return out;
    }

    String header(Message m, String name) throws Exception {
        String[] values = m.getHeader(name);
        return values == null ? null : values[0];
    }

    List<ConversationEntry> entries(String reference, long workspace) {
        var team = new ConversationViewer("agent", null, false, false, false, Set.of(workspace), false, null,
                Optional.of(Set.of(1L)));
        return store.entries(store.open(reference, team));
    }

    /** Creates a profile, identity and workspace signature through the module's settings screens. */
    String configureSending(long workspace) {
        var all = sections.all();
        String profile = all.get("mail.smtp-profiles").save(admin, null, Map.of("name", "Local", "transport", "smtp",
                "host", "127.0.0.1", "port", String.valueOf(mail.getSmtp().getPort()), "security", "none", "auth", "none"));
        String identity = all.get("mail.identities").save(admin, null, Map.of("name", "Support",
                "workspaceId", String.valueOf(workspace), "fromAddress", "support@team.test", "fromName", "Support team",
                "profile", profile, "allowedDomains", "team.test", "subjectReference", "true"));
        all.get("mail.signatures").save(admin, null, Map.of("name", "Default", "scope", "workspace",
                "workspaceId", String.valueOf(workspace), "text", "{{identity.name}} - {{conversation.reference}}",
                "lockPersonal", "false"));
        return identity;
    }
}
