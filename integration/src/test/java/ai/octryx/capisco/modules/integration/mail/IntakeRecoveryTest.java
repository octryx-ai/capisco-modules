package ai.octryx.capisco.modules.integration.mail;

import ai.octryx.capisco.modules.mail.intake.IntakeLog;
import ai.octryx.capisco.modules.mail.store.MailCollections;
import com.icegreen.greenmail.imap.ImapHostManager;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

/** Restarts and folder resets never place the same delivery twice. */
class IntakeRecoveryTest extends MailTestBase {

    static String customerMail(String id, String text) {
        return """
                From: customer@example.test
                To: support@team.test
                Subject: Restart check
                Message-ID: <%s@example.test>

                %s
                """.formatted(id, text);
    }

    @Test
    @DisplayName("Interrupted after the store took the mail, or before the cursor moved: still one entry, one workflow")
    void restartDuringProcessing() throws Exception {
        TestMailbox box = mailbox(400, "INBOX");
        deliver(customerMail("r1", "First"), "support@team.test");
        poll(box);
        String reference = (String) triggers.fired.values().iterator().next().get("conversation");
        assertEquals(1, entries(reference, 400).size());

        var records = host.records();
        String collection = MailCollections.intake(box.id());
        var done = records.list(collection, IntakeLog.DONE, 10).getFirst();
        Map<String, Object> interrupted = new LinkedHashMap<>(done.data());
        interrupted.put("raw", java.util.Base64.getEncoder().encodeToString(
                customerMail("r1", "First").replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8)));
        interrupted.remove("outcome");
        records.put(collection, done.key(), done.tenantId(), IntakeLog.PROCESSING, interrupted);
        records.delete(MailCollections.MESSAGES, "a" + box.id() + "|<r1@example.test>");
        poll(box);
        assertEquals(1, entries(reference, 400).size(), "the resumed delivery found its entry instead of adding one");
        assertEquals(1, triggers.fired.size(), "the trigger key is the delivery, so it fires once");

        box.cursors.put("lastUid", "0");
        poll(box);
        assertEquals(1, entries(reference, 400).size(), "a repeated fetch is recognised by the delivery key");
    }

    @Test
    @DisplayName("A changed UIDVALIDITY reads the folder again; known mail is recognised by content, new mail is placed")
    void uidValidityChange() throws Exception {
        ImapHostManager imap = mail.getManagers().getImapHostManager();
        var user = mail.getManagers().getUserManager().getUser("support");
        imap.createMailbox(user, "Support");
        TestMailbox box = mailbox(410, "Support");
        appendTo("Support", customerMail("u1", "One"));
        appendTo("Support", customerMail("u2", "Two"));
        poll(box);
        assertEquals(2, triggers.fired.size());
        String before = box.cursors.get("uidValidity");

        imap.deleteMailbox(user, "Support");
        Thread.sleep(1100); // GreenMail derives UIDVALIDITY from the time in seconds
        imap.createMailbox(user, "Support");
        appendTo("Support", customerMail("u1", "One"));
        appendTo("Support", customerMail("u2", "Two"));
        appendTo("Support", customerMail("u3", "Three"));
        poll(box);
        assertNotEquals(before, box.cursors.get("uidValidity"), "GreenMail gave the new folder a new UIDVALIDITY");
        assertEquals(3, triggers.fired.size(), "only the new mail was placed");
        long duplicates = host.records().list(MailCollections.intake(box.id()), IntakeLog.DONE, 20).stream()
                .filter(r -> "DUPLICATE".equals(r.data().get("outcome"))).count();
        assertEquals(2, duplicates);
        assertTrue(module().diagnostics().latest(50).stream().anyMatch(r -> "UIDVALIDITY changed".equals(r.text("outcome"))));
    }

    void appendTo(String folder, String raw) throws Exception {
        var user = mail.getManagers().getUserManager().getUser("support");
        var box = mail.getManagers().getImapHostManager().getFolder(user, folder);
        box.appendMessage(new MimeMessage(Session.getInstance(new Properties()),
                new ByteArrayInputStream(raw.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8))),
                new jakarta.mail.Flags(), new java.util.Date());
    }
}
