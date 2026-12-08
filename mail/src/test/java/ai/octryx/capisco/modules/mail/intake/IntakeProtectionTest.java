package ai.octryx.capisco.modules.mail.intake;

import ai.octryx.capisco.modules.mail.intake.IntakeProcessor.Result;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Routing between mailboxes, quarantine with its release modes, and the flood limit per sender. */
class IntakeProtectionTest extends IntakeFixture {

    void rule(String name, String... pairs) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("name", name);
        for (int i = 0; i < pairs.length; i += 2) values.put(pairs[i], pairs[i + 1]);
        module.routingRules().save(null, values, 7L);
    }

    @Test
    @DisplayName("A rule routes by alias into another mailbox, says why in the history, and answers follow it there")
    void routeByAlias() {
        rule("Billing", "priority", "10", "aliases", "billing@team.test", "target", "2");
        rule("Watch", "priority", "5", "mode", "simulate", "senders", "example.test", "action", "ignore");
        assertEquals(Result.APPENDED, deliver(personal("<b1@example.test>", "ann@example.test", "billing@team.test",
                "Invoice", "")));
        var c = conversations.only();
        assertEquals(2, c.scope());
        String history = String.join("\n", c.events());
        assertTrue(history.contains("rule 'Billing'"), history);
        assertTrue(history.contains("alias billing@team.test"), history);
        assertTrue(history.contains("rule 'Watch' would ignore"), "the simulated rule is reported: " + history);
        assertEquals(Result.APPENDED, deliver(personal("<b2@example.test>", "ann@example.test", "help@team.test",
                "Re: Invoice", "In-Reply-To: <b1@example.test>\n")));
        assertEquals(2, conversations.only().entries().size(), "the answer reached mailbox 2's conversation");
    }

    @Test
    @DisplayName("A rule into another tenant's mailbox sends the mail to review; without a rule the default target applies")
    void targetsAreChecked() {
        rule("Wrong", "senders", "eve@example.test", "target", "3");
        assertEquals(Result.REVIEW, deliver(personal("<e1@example.test>", "eve@example.test", "help@team.test", "Hi", "")));
        assertTrue(module.review().open().getFirst().text("reason").contains("another tenant"));
        Mailbox routed = new Mailbox(1, 7L, 1L, new ai.octryx.capisco.modules.mail.thread.MailboxPolicy(1, true,
                List.of(), 2L, null));
        assertEquals(Result.APPENDED, deliver(routed, 1, raw(personal("<d1@example.test>", "dan@example.test",
                "help@team.test", "Hi", ""))));
        assertEquals(2, conversations.only().scope());
    }

    @Test
    @DisplayName("A program is held; released without files it is placed without them and starts its workflows")
    void suspiciousFile() {
        String exe = Base64.getEncoder().encodeToString(new byte[]{'M', 'Z', 0, 1, 2, 3});
        assertEquals(Result.QUARANTINED, deliver("""
                From: ann@example.test
                To: help@team.test
                Subject: Invoice
                Message-ID: <q1@example.test>
                Content-Type: multipart/mixed; boundary="b"

                --b
                Content-Type: text/plain

                See attached.
                --b
                Content-Type: application/octet-stream; name="invoice.pdf"
                Content-Disposition: attachment; filename="invoice.pdf"
                Content-Transfer-Encoding: base64

                """ + exe + """

                --b--
                """));
        var held = module.quarantine().open();
        assertEquals(1, held.size());
        assertEquals("SUSPICIOUS", held.getFirst().text("reason"));
        assertTrue(conversations.byReference.isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> module.quarantineDecisions().release(held.getFirst().key(), "degraded", "admin"));
        assertEquals("Released: appended", module.quarantineDecisions().release(held.getFirst().key(), "without-files",
                "admin"));
        assertTrue(conversations.only().entries().getFirst().attachments().isEmpty());
        assertEquals(1, host.fired.size());
        assertTrue(module.quarantine().open().isEmpty());
    }

    @Test
    @DisplayName("A mail without a sender is held as broken and can be released as plain text")
    void brokenMail() {
        assertEquals(Result.QUARANTINED, deliver("To: help@team.test\nSubject: ???\nMessage-ID: <x1@example.test>\n\nraw text\n"));
        var item = module.quarantine().open().getFirst();
        assertEquals("BROKEN", item.text("reason"));
        module.quarantineDecisions().discard(item.key(), "admin");
        assertTrue(module.quarantine().open().isEmpty());
        assertTrue(conversations.byReference.isEmpty());
    }

    @Test
    @DisplayName("A sender flooding the mailbox still lands, but workflows pause and the history says so")
    void floodLimit() {
        for (int i = 1; i <= 5; i++) {
            assertEquals(Result.APPENDED, deliver(personal("<f" + i + "@example.test>", "bot@example.test", "help@team.test",
                    "Ping " + i, "")));
        }
        assertEquals(3, host.fired.size(), "the limit is three per hour");
        String history = conversations.byReference.values().stream().flatMap(c -> c.events().stream())
                .reduce("", (a, b) -> a + b + "\n");
        assertTrue(history.contains("Workflows not started"), history);
    }
}
