package ai.octryx.capisco.modules.integration.mail;

import ai.octryx.capisco.conversation.model.EntryKind;
import ai.octryx.capisco.moduleapi.workflow.NodeCall;
import ai.octryx.capisco.modules.mail.send.SendMailNode;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** In through IMAP, into a core conversation, out through the outbox and SMTP, and the customer's answer back. */
class MailRoundTripTest extends MailTestBase {

    static final String FIRST = """
            From: Customer <customer@example.test>
            To: support@team.test
            Subject: Printer is offline
            Message-ID: <first.1@example.test>
            MIME-Version: 1.0
            Content-Type: multipart/mixed; boundary="m"

            --m
            Content-Type: text/plain; charset=UTF-8

            The printer on floor 2 is offline.
            --m
            Content-Type: text/plain; name="log.txt"
            Content-Disposition: attachment; filename="log.txt"

            error 42
            --m--
            """;

    @Test
    @DisplayName("Mail in, conversation with file, reply with signature and headers, customer answer threads back")
    void roundTrip() throws Exception {
        TestMailbox box = mailbox(100, "INBOX");
        String identity = configureSending(100);
        deliver(FIRST, "support@team.test");
        assertEquals(1, poll(box).received());

        var started = triggers.fired.values().iterator().next();
        String reference = (String) started.get("conversation");
        assertEquals(Boolean.TRUE, started.get("newConversation"));
        var first = entries(reference, 100);
        assertEquals(1, first.size());
        assertEquals("<first.1@example.test>", first.getFirst().getExternalId());
        @SuppressWarnings("unchecked") List<String> files = (List<String>) started.get("attachments");
        assertEquals(1, files.size());
        var file = host.conversations().attachment(100, files.getFirst()).orElseThrow();
        assertEquals("log.txt", file.filename());
        assertEquals("error 42", new String(file.content()).strip());
        assertTrue(host.conversations().attachment(101, files.getFirst()).isEmpty(), "not from another workspace");

        var node = new SendMailNode(module());
        Map<String, Object> result = node.execute(new NodeCall("n1", Map.of("conversation", reference,
                "identity", identity, "text", "We are on it.", "attachments", files.getFirst(), "automatic", "false"),
                Map.of(), "root", 100L, 1L));
        assertEquals(Boolean.TRUE, result.get("success"), String.valueOf(result));
        assertEquals("workspace default", result.get("signature"));
        assertEquals(1, outbox.runOnce());

        var sent = inbox("customer@example.test");
        assertEquals(1, sent.size());
        var reply = sent.getFirst();
        String messageId = header(reply, "Message-ID");
        assertEquals(result.get("messageId"), messageId);
        assertTrue(messageId.startsWith("<" + reference + "."), messageId);
        assertEquals("<first.1@example.test>", header(reply, "In-Reply-To"));
        assertEquals("<first.1@example.test>", header(reply, "References"));
        assertEquals("Re: Printer is offline [" + reference + "]", reply.getSubject());
        assertNull(header(reply, "Auto-Submitted"), "a person's reply is not marked automatic");
        var parts = (MimeMultipart) reply.getContent();
        String body = String.valueOf(parts.getBodyPart(0).getContent());
        assertTrue(body.contains("We are on it.\n\n-- \nSupport team - " + reference) || body.contains("We are on it.\r\n\r\n-- \r\nSupport team - " + reference), body);
        assertEquals("log.txt", parts.getBodyPart(1).getFileName());

        deliver("""
                From: customer@example.test
                To: support@team.test
                Subject: Re: Printer is offline
                Message-ID: <answer.2@example.test>
                In-Reply-To: %s
                References: <first.1@example.test> %s

                Thanks, it works again.
                """.formatted(messageId, messageId), "support@team.test");
        assertEquals(1, poll(box).received());
        var all = entries(reference, 100);
        assertEquals(List.of(EntryKind.MESSAGE_IN, EntryKind.MESSAGE_OUT, EntryKind.MESSAGE_IN),
                all.stream().map(e -> e.getKind()).toList());
        assertEquals(all.get(1).getEntryUid(), all.get(2).getParentUid(), "the answer's parent is our reply");
        assertEquals(2, triggers.fired.size(), "both customer mails started workflows");
        assertEquals("SENT", all.get(1).getDeliveryStatus());
    }

    @Test
    @DisplayName("Switched off, the subject carries no reference; a mail with only the subject reference still threads")
    void subjectReference() throws Exception {
        TestMailbox box = mailbox(110, "INBOX");
        String identity = configureSending(110);
        var identities = sections.all().get("mail.identities");
        var values = new java.util.HashMap<>(identities.rows(admin).stream().filter(r -> r.id().equals(identity))
                .findFirst().orElseThrow().values());
        values.put("subjectReference", "false");
        identities.save(admin, identity, values);
        deliver(FIRST.replace("first.1", "first.110"), "support@team.test");
        poll(box);
        String reference = (String) triggers.fired.values().iterator().next().get("conversation");
        var result = new SendMailNode(module()).execute(new NodeCall("n", Map.of("conversation", reference,
                "identity", identity, "text", "Hello", "automatic", "false"), Map.of(), "root", 110L, 1L));
        assertEquals(Boolean.TRUE, result.get("success"), String.valueOf(result));
        outbox.runOnce();
        assertEquals("Re: Printer is offline", inbox("customer@example.test").getLast().getSubject());

        deliver("""
                From: customer@example.test
                To: support@team.test
                Subject: Another question [%s]
                Message-ID: <subject.only@example.test>

                Headers were lost by my client.
                """.formatted(reference), "support@team.test");
        poll(box);
        assertEquals(3, entries(reference, 110).size(), "the bracketed reference threads as the last resort");
    }
}
