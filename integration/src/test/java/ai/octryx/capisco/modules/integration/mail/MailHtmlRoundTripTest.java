package ai.octryx.capisco.modules.integration.mail;

import ai.octryx.capisco.moduleapi.workflow.NodeCall;
import ai.octryx.capisco.modules.mail.send.SendMailNode;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MailHtmlRoundTripTest extends MailTestBase {

    @Test
    void workspaceLayoutPreviewAndSmtpBothRenderHtml() throws Exception {
        long workspace = 160L;
        var box = mailbox(workspace, "INBOX");
        String identity = configureSending(workspace);
        var layouts = sections.all().get("mail.layouts");
        String layout = layouts.save(admin, null, Map.of("name", "Branded reply", "identity", identity,
                "workspaceId", String.valueOf(workspace), "footer", "Customer support"));
        var preview = layouts.run(admin, "preview", layout, Map.of());
        assertTrue(preview.html().contains("Customer support"));
        assertTrue(preview.html().contains("max-width: 600px"));
        var test = layouts.run(admin, "test-send", layout, Map.of("to", "customer@example.test"));
        assertTrue(test.ok(), test.message());
        assertTrue(inbox("customer@example.test").getFirst().isMimeType("multipart/alternative"));

        deliver(MailRoundTripTest.FIRST, "support@team.test");
        assertEquals(1, poll(box).received());
        String reference = (String) triggers.fired.values().iterator().next().get("conversation");
        triggers.hooks.put(workspace, () -> List.of(Map.of("response", Map.of(
                "append", List.of(Map.of("format", "markdown", "content", "Try our **support guide**."))))));

        var result = new SendMailNode(module()).execute(new NodeCall("n", Map.of("conversation", reference,
                "identity", identity, "text", "We are on it.\nExpect an update tomorrow.", "layout", "auto",
                "format", "html+text", "automatic", "false"), Map.of(), "root", workspace, 1L));
        assertEquals(Boolean.TRUE, result.get("success"), String.valueOf(result));
        assertEquals(1, outbox.runOnce());

        var mail = inbox("customer@example.test").getLast();
        assertTrue(mail.isMimeType("multipart/alternative"), mail.getContentType());
        var parts = (MimeMultipart) mail.getContent();
        assertEquals(2, parts.getCount());
        assertTrue(parts.getBodyPart(0).isMimeType("text/plain"));
        assertTrue(parts.getBodyPart(1).isMimeType("text/html"));
        String plain = String.valueOf(parts.getBodyPart(0).getContent()).replace("\r\n", "\n");
        String html = String.valueOf(parts.getBodyPart(1).getContent());
        assertTrue(plain.contains("We are on it.\nExpect an update tomorrow."), plain);
        assertTrue(plain.contains("Try our support guide."), plain);
        assertTrue(plain.contains("Customer support"), plain);
        assertTrue(html.contains("<strong>support guide</strong>"), html);
        assertTrue(html.contains("max-width: 600px"), html);
        assertTrue(html.contains("Support team - " + reference), html);
    }

    @Test
    void timeoutSendsTheOriginalTextWithoutHookChanges() throws Exception {
        long workspace = 161L;
        var box = mailbox(workspace, "INBOX");
        String identity = configureSending(workspace);
        deliver(MailRoundTripTest.FIRST.replace("first.1", "first.161"), "support@team.test");
        assertEquals(1, poll(box).received());
        String reference = (String) triggers.fired.values().iterator().next().get("conversation");
        triggers.hooks.put(workspace, () -> {
            throw new IllegalStateException("Workspace hook timed out", new java.util.concurrent.TimeoutException());
        });
        var result = new SendMailNode(module()).execute(new NodeCall("n", Map.of("conversation", reference,
                "identity", identity, "text", "Original message", "signature", "none", "format", "text",
                "automatic", "false"), Map.of(), "root", workspace, 1L));
        assertEquals(Boolean.TRUE, result.get("success"), String.valueOf(result));
        assertEquals(1, outbox.runOnce());
        var mail = inbox("customer@example.test").getFirst();
        assertTrue(mail.isMimeType("text/plain"));
        assertEquals("Original message", String.valueOf(mail.getContent()).strip());
    }
}
