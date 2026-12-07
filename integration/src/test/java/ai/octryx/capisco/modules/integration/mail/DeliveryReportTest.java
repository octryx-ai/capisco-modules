package ai.octryx.capisco.modules.integration.mail;

import ai.octryx.capisco.conversation.model.EntryKind;
import ai.octryx.capisco.conversation.model.EntryVisibility;
import ai.octryx.capisco.moduleapi.workflow.NodeCall;
import ai.octryx.capisco.modules.mail.send.SendMailNode;
import ai.octryx.capisco.modules.mail.store.Values;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** A delivery status notification (RFC 3464) is matched to the sent message and its recipient. */
class DeliveryReportTest extends MailTestBase {

    @Test
    @DisplayName("A bounce for our reply becomes an internal event and a recipient status; an unknown one goes to review")
    void bounce() throws Exception {
        TestMailbox box = mailbox(300, "INBOX");
        String identity = configureSending(300);
        deliver("""
                From: customer@example.test
                Cc: gone@example.test
                To: support@team.test
                Subject: Two of us
                Message-ID: <two.300@example.test>

                Please answer both of us.
                """, "support@team.test");
        poll(box);
        String reference = (String) triggers.fired.values().iterator().next().get("conversation");
        var result = new SendMailNode(module()).execute(new NodeCall("n", Map.of("conversation", reference,
                "identity", identity, "text", "Answer to both", "automatic", "false"), Map.of(), "root", 300L, 1L));
        String messageId = (String) result.get("messageId");
        outbox.runOnce();

        deliver("""
                From: MAILER-DAEMON@mx.example.test
                To: support@team.test
                Subject: Undelivered Mail Returned to Sender
                Message-ID: <dsn.300@mx.example.test>
                Auto-Submitted: auto-replied
                MIME-Version: 1.0
                Content-Type: multipart/report; report-type=delivery-status; boundary="r"

                --r
                Content-Type: text/plain

                Delivery failed.
                --r
                Content-Type: message/delivery-status

                Reporting-MTA: dns; mx.example.test

                Final-Recipient: rfc822; gone@example.test
                Action: failed
                Status: 5.1.1
                Diagnostic-Code: smtp; 550 5.1.1 user unknown

                --r
                Content-Type: text/rfc822-headers

                Message-ID: %s
                Subject: Re: Two of us

                --r--
                """.formatted(messageId), "support@team.test");
        poll(box);
        var entries = entries(reference, 300);
        var event = entries.getLast();
        assertEquals(EntryKind.EVENT, event.getKind());
        assertEquals(EntryVisibility.INTERNAL, event.getVisibility());
        assertTrue(event.getBodyText().contains("gone@example.test: failed 5.1.1"), event.getBodyText());
        assertEquals(1, triggers.fired.size(), "a report starts no workflow");
        var sent = module().index().sent(messageId).orElseThrow();
        assertEquals("REPORTED", sent.state());
        assertTrue(String.valueOf(sent.data().get("reports")).contains("gone@example.test"));

        deliver("""
                From: MAILER-DAEMON@mx.example.test
                To: support@team.test
                Subject: Undelivered
                Message-ID: <dsn.unknown@mx.example.test>
                Content-Type: multipart/report; report-type=delivery-status; boundary="r"

                --r
                Content-Type: message/delivery-status

                Final-Recipient: rfc822; x@example.test
                Action: failed
                Status: 5.0.0

                --r
                Content-Type: text/rfc822-headers

                Message-ID: <not-ours@elsewhere.test>

                --r--
                """, "support@team.test");
        poll(box);
        assertTrue(module().review().open().stream().anyMatch(r -> Values.text(r.data(), "reason")
                .contains("unknown message")), "an unmatched report waits for a person");
    }
}
