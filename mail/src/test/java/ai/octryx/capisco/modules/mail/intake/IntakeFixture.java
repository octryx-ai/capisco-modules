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

/** Intake against in-memory conversations: three mailboxes, two of them in one tenant, and a fixed clock. */
abstract class IntakeFixture {

    final TestHost host = new TestHost();
    final MemoryConversations conversations = new MemoryConversations();
    final MailModule module;
    final Mailbox inbox = new Mailbox(1, 7L, 1L, new MailboxPolicy(1, true, List.of()));
    long uid = 0;

    IntakeFixture() {
        host.conversations = conversations;
        host.accounts.add(new AccountSummary(1, "Support", 7L, 1L, true));
        host.accounts.add(new AccountSummary(2, "Billing", 7L, 1L, true));
        host.accounts.add(new AccountSummary(3, "Other tenant", 8L, 2L, true));
        MailSettings settings = MailSettings.defaults().withProtection(
                new MailProtection(3, 60, 100, 30, MailProtection.HELD_EXTENSIONS));
        module = new MailModule(host, settings, Clock.fixed(Instant.parse("2026-12-07T10:00:00Z"), ZoneOffset.UTC));
    }

    static byte[] raw(String text) {
        return text.stripIndent().replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    static String personal(String id, String from, String to, String subject, String extra) {
        return "From: " + from + "\nTo: " + to + "\nSubject: " + subject + "\nMessage-ID: " + id + "\n" + extra
                + "Content-Type: text/plain; charset=utf-8\n\nHello, this is " + id + "\n";
    }

    Result deliver(Mailbox mailbox, long validity, byte[] content) {
        long next = ++uid;
        assertTrue(module.intake().receive(mailbox, "INBOX", validity, next, content));
        String key = IntakeLog.key(mailbox.tenantId(), mailbox.accountId(), "INBOX", validity, next);
        return module.processor().process(mailbox, module.intake().find(mailbox.accountId(), key).orElseThrow());
    }

    Result deliver(String text) {
        return deliver(inbox, 1, raw(text));
    }
}
