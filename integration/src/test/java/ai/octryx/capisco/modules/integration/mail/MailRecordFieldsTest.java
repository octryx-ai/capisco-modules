package ai.octryx.capisco.modules.integration.mail;

import ai.octryx.capisco.conversation.repository.ConversationRepository;
import ai.octryx.capisco.moduleapi.workflow.NodeCall;
import ai.octryx.capisco.modules.mail.send.SendMailNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** A reply names fields of the ticket its conversation is about: {{record.priority}} in the text. */
class MailRecordFieldsTest extends MailTestBase {

    @Autowired ConversationRepository conversations;

    @Test
    void replyFillsRecordFields() throws Exception {
        long workspace = 170L;
        var box = mailbox(workspace, "INBOX");
        String identity = configureSending(workspace);
        deliver(MailRoundTripTest.FIRST, "support@team.test");
        assertEquals(1, poll(box).received());
        String reference = (String) triggers.fired.values().iterator().next().get("conversation");
        var c = conversations.findAll().stream().filter(x -> reference.equals(x.getPublicRef())).findFirst().orElseThrow();
        c.setRecordKind("OBJECT");
        c.setRecordType("ticket");
        c.setRecordKey("T-9");
        conversations.save(c);

        var result = new SendMailNode(module()).execute(new NodeCall("n", Map.of("conversation", reference,
                "identity", identity, "text", "Priority {{record.priority}}, due {{ record.due_at }}.",
                "format", "text", "automatic", "false"), Map.of(), "root", workspace, 1L));
        assertEquals(Boolean.TRUE, result.get("success"), String.valueOf(result));
        assertEquals(1, outbox.runOnce());
        String text = String.valueOf(inbox("customer@example.test").getLast().getContent());
        assertTrue(text.contains("Priority High, due 2026-12-09."), text);
    }
}
