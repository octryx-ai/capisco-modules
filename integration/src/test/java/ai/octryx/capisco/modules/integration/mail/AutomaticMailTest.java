package ai.octryx.capisco.modules.integration.mail;

import ai.octryx.capisco.moduleapi.workflow.NodeCall;
import ai.octryx.capisco.modules.mail.send.SendMailNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Automatic mail (RFC 3834) is attached where it belongs but never starts workflows or gets an automatic answer. */
class AutomaticMailTest extends MailTestBase {

    @Test
    @DisplayName("An absence notice joins its conversation without a trigger; no automatic answer goes back")
    void absenceNotice() throws Exception {
        TestMailbox box = mailbox(200, "INBOX");
        String identity = configureSending(200);
        deliver("""
                From: customer@example.test
                To: support@team.test
                Subject: Order question
                Message-ID: <q.200@example.test>

                Where is my order?
                """, "support@team.test");
        poll(box);
        String reference = (String) triggers.fired.values().iterator().next().get("conversation");
        var auto = new SendMailNode(module());
        var first = auto.execute(new NodeCall("n", Map.of("conversation", reference, "identity", identity,
                "text", "We received your mail."), Map.of(), null, 200L, 1L));
        assertEquals(Boolean.TRUE, first.get("sent"), String.valueOf(first));
        outbox.runOnce();
        var receipt = inbox("customer@example.test").getLast();
        assertEquals("auto-replied", header(receipt, "Auto-Submitted"), "an automatic answer says so");
        String ours = header(receipt, "Message-ID");

        deliver("""
                From: customer@example.test
                To: support@team.test
                Subject: Out of office: Re: Order question
                Message-ID: <ooo.200@example.test>
                In-Reply-To: %s
                Auto-Submitted: auto-replied

                I am away until Monday.
                """.formatted(ours), "support@team.test");
        poll(box);
        assertEquals(3, entries(reference, 200).size(), "the notice is part of the conversation");
        assertEquals(1, triggers.fired.size(), "but it starts no workflow, so nothing reopens or answers");

        var again = auto.execute(new NodeCall("n", Map.of("conversation", reference, "identity", identity,
                "text", "Another automatic answer"), Map.of(), null, 200L, 1L));
        assertEquals(Boolean.FALSE, again.get("sent"));
        assertTrue(String.valueOf(again.get("skipped")).contains("automatic"), String.valueOf(again));

        deliver("""
                From: customer@example.test
                To: support@team.test
                Subject: Re: Order question
                Message-ID: <back.200@example.test>
                In-Reply-To: %s

                I am back, any news?
                """.formatted(ours), "support@team.test");
        poll(box);
        var afterReturn = auto.execute(new NodeCall("n", Map.of("conversation", reference, "identity", identity,
                "text", "Your mail arrived."), Map.of(), null, 200L, 1L));
        assertEquals(Boolean.TRUE, afterReturn.get("sent"), "a personal mail lifts the block: " + afterReturn);

        deliver("""
                From: newsletter@lists.example.test
                To: support@team.test
                Subject: Weekly news
                Message-ID: <news.1@lists.example.test>
                List-Id: <news.lists.example.test>
                Precedence: bulk

                News.
                """, "support@team.test");
        deliver("""
                From: someone@example.test
                To: support@team.test
                Subject: Auto: away
                Message-ID: <ooo.unrelated@example.test>
                Auto-Submitted: auto-generated

                Away.
                """, "support@team.test");
        poll(box);
        assertEquals(2, triggers.fired.size(), "uncorrelated automatic and bulk mail start nothing");
        var routed = module().diagnostics().latest(50).stream().filter(r -> "ROUTE".equals(r.state()))
                .map(r -> r.text("outcome")).toList();
        assertTrue(routed.contains("IGNORE"), "routing ignores automatic mail without a conversation: " + routed);
    }
}
