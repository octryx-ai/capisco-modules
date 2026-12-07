package ai.octryx.capisco.modules.mail.intake;

import ai.octryx.capisco.moduleapi.inbound.AccountSummary;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.MailProtection;
import ai.octryx.capisco.modules.mail.MailSettings;
import ai.octryx.capisco.modules.mail.intake.IntakeProcessor.Result;
import ai.octryx.capisco.modules.mail.support.MemoryConversations;
import ai.octryx.capisco.modules.mail.support.TestHost;
import ai.octryx.capisco.modules.mail.thread.MailboxPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Intake end to end: placement, duplicates, classes and delivery reports. */
class IntakeFlowTest extends IntakeFixture {

    @Test
    @DisplayName("Personal mail starts a conversation and its workflows once; an answer joins it")
    void placeAndAnswer() {
        assertEquals(Result.APPENDED, deliver(personal("<m1@example.test>", "ann@example.test", "help@team.test", "Help", "")));
        var c = conversations.only();
        assertEquals(1, c.scope());
        assertEquals(1, host.fired.size());
        assertEquals(Result.APPENDED, deliver(personal("<m2@example.test>", "ann@example.test", "help@team.test", "Re: Help",
                "In-Reply-To: <m1@example.test>\n")));
        assertEquals(2, conversations.only().entries().size());
    }

    @Test
    @DisplayName("Bit-identical replays and a refetch after a UIDVALIDITY change are recognised as duplicates")
    void replayAndUidValidity() {
        byte[] content = raw(personal("<r1@example.test>", "ann@example.test", "help@team.test", "Once", ""));
        assertEquals(Result.APPENDED, deliver(inbox, 1, content));
        assertEquals(Result.DUPLICATE, deliver(inbox, 1, content), "the same bytes under another UID");
        assertEquals(Result.DUPLICATE, deliver(inbox, 99, content), "the folder was rebuilt with a new UIDVALIDITY");
        assertEquals(1, conversations.only().entries().size());
        assertEquals(1, host.fired.size());
        assertEquals(Result.REVIEW, deliver(personal("<r1@example.test>", "eve@example.test", "help@team.test", "Other", "")),
                "the same Message-ID with other content is a collision");
    }

    @Test
    @DisplayName("Automatic mail never starts a conversation or workflows; it blocks automatic answers to its sender")
    void automaticMail() {
        assertEquals(Result.IGNORED, deliver(personal("<a1@example.test>", "ann@example.test", "help@team.test",
                "Out of office", "Auto-Submitted: auto-replied\n")));
        assertEquals(Result.IGNORED, deliver(personal("<l1@example.test>", "list@example.test", "help@team.test",
                "Digest", "List-Id: <news.example.test>\n")));
        assertTrue(conversations.byReference.isEmpty());
        assertTrue(host.fired.isEmpty());
        assertTrue(host.records.find("mail.automatic-sender", "ann@example.test").isPresent());
        deliver(personal("<p1@example.test>", "ann@example.test", "help@team.test", "Real question", ""));
        assertTrue(host.records.find("mail.automatic-sender", "ann@example.test").isEmpty(),
                "a personal mail lifts the block");
    }

    @Test
    @DisplayName("A delivery report updates the named recipient of the sent message and notes it in the conversation")
    void deliveryReport() {
        deliver(personal("<m1@example.test>", "ann@example.test", "help@team.test", "Help", ""));
        String reference = conversations.only().reference();
        module.index().putSent("<C-1.abc@team.test>", 7L, "SENT", Map.of("recipients",
                List.of("ann@example.test", "gone@example.test"), "reference", reference));
        Result result = deliver("""
                From: MAILER-DAEMON@mx.example.test
                Return-Path: <>
                Message-ID: <dsn1@mx.example.test>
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

                --r
                Content-Type: text/rfc822-headers

                Message-ID: <C-1.abc@team.test>

                --r--
                """);
        assertEquals(Result.REPORT, result);
        var sent = module.index().sent("<C-1.abc@team.test>").orElseThrow();
        assertEquals("REPORTED", sent.state());
        assertTrue(String.valueOf(sent.data().get("reports")).contains("gone@example.test"));
        assertFalse(String.valueOf(sent.data().get("reports")).contains("ann@example.test"));
        assertTrue(conversations.only().events().stream().anyMatch(e -> e.startsWith("mail.delivery-report")));
        assertEquals(1, conversations.only().entries().size(), "the report is not an entry");
    }

    @Test
    @DisplayName("A report for a message we never sent goes to review")
    void unknownReport() {
        Result result = deliver("""
                From: MAILER-DAEMON@mx.example.test
                Message-ID: <dsn2@mx.example.test>
                Content-Type: multipart/report; report-type=delivery-status; boundary="r"

                --r
                Content-Type: message/delivery-status

                Reporting-MTA: dns; mx.example.test

                Final-Recipient: rfc822; x@example.test
                Action: failed
                Status: 5.0.0

                --r
                Content-Type: text/rfc822-headers

                Message-ID: <unknown@team.test>

                --r--
                """);
        assertEquals(Result.REVIEW, result);
        assertEquals(1, module.review().open().size());
    }
}
