package ai.octryx.capisco.modules.mail.thread;

import ai.octryx.capisco.moduleapi.messaging.AppendResult;
import ai.octryx.capisco.moduleapi.messaging.ConversationGateway;
import ai.octryx.capisco.moduleapi.messaging.InboundEntry;
import ai.octryx.capisco.modules.mail.parse.MailClass;
import ai.octryx.capisco.modules.mail.parse.ParsedMail;
import ai.octryx.capisco.modules.mail.support.TestHost;
import ai.octryx.capisco.modules.mail.thread.ThreadDecision.Outcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ThreadResolverTest {

    /** Conversations of mailbox 1 only: ids, participants and merged references. */
    static class Scope implements ConversationGateway {
        final Map<String, List<String>> ids = new HashMap<>();
        final Map<String, List<String>> people = new HashMap<>();
        final Map<String, String> merged = new HashMap<>();

        @Override public AppendResult appendInbound(InboundEntry entry) { throw new UnsupportedOperationException(); }

        @Override
        public Optional<String> resolveReference(long accountId, String reference) {
            String ref = merged.getOrDefault(reference, reference);
            return accountId == 1 && people.containsKey(ref) ? Optional.of(ref) : Optional.empty();
        }

        @Override public List<PublicEntry> publicHistory(long accountId, String reference) { return List.of(); }

        @Override
        public List<String> locate(long accountId, String channel, String externalId) {
            return accountId == 1 ? ids.getOrDefault(externalId, List.of()) : List.of();
        }

        @Override
        public List<String> participants(long accountId, String reference) {
            return people.getOrDefault(reference, List.of());
        }
    }

    final TestHost host = new TestHost();
    final ReplyTokens tokens = new ReplyTokens(host);
    final Scope scope = new Scope();
    final ThreadResolver resolver = new ThreadResolver(scope, tokens);
    final MailboxPolicy mailbox = new MailboxPolicy(1, true, List.of("partner.test"));

    {
        scope.people.put("C-AAAA1111", List.of("ann@example.test"));
        scope.people.put("C-BBBB2222", List.of("ann@example.test"));
        scope.ids.put("<a1@example.test>", List.of("C-AAAA1111"));
        scope.ids.put("<b1@example.test>", List.of("C-BBBB2222"));
    }

    static ParsedMail mail(String from, List<String> inReplyTo, List<String> references, String subject) {
        return new ParsedMail("<new@example.test>", inReplyTo, references, subject, from, null, List.of(), List.of(), null,
                Map.of(), "text", null, List.of(), null, "0");
    }

    @Test
    @DisplayName("In-Reply-To, then References right to left, then the subject reference")
    void precedence() {
        var d = resolver.decide(mailbox, mail("ann@example.test", List.of("<a1@example.test>"), List.of(), "x"), MailClass.PERSONAL);
        assertEquals(Outcome.INTO, d.outcome());
        assertEquals("C-AAAA1111", d.reference());
        assertEquals("In-Reply-To", d.rule());

        d = resolver.decide(mailbox, mail("ann@example.test", List.of(), List.of("<a1@example.test>", "<unknown@x.test>"),
                "x"), MailClass.PERSONAL);
        assertEquals("References", d.rule());
        assertEquals("C-AAAA1111", d.reference());

        d = resolver.decide(mailbox, mail("ann@example.test", List.of(), List.of(), "Re: help [C-BBBB2222]"), MailClass.PERSONAL);
        assertEquals("subject reference", d.rule());
        assertEquals("C-BBBB2222", d.reference());

        d = resolver.decide(mailbox, mail("ann@example.test", List.of("<a1@example.test>"), List.of(), "Re [C-BBBB2222]"),
                MailClass.PERSONAL);
        assertEquals("C-AAAA1111", d.reference(), "a header match wins over another subject reference");
        assertNotNull(d.reason());
    }

    @Test
    @DisplayName("A signed reply token leads back even without an index entry; a forged one does not")
    void replyToken() {
        String ours = tokens.messageId("C-BBBB2222", "team.test");
        var d = resolver.decide(mailbox, mail("ann@example.test", List.of(ours), List.of(), "x"), MailClass.PERSONAL);
        assertEquals("reply token", d.rule());
        assertEquals("C-BBBB2222", d.reference());
        String forged = ours.replace("C-BBBB2222", "C-AAAA1111");
        var f = resolver.decide(mailbox, mail("ann@example.test", List.of(forged), List.of(), "x"), MailClass.PERSONAL);
        assertEquals(Outcome.NEW, f.outcome());
        scope.merged.put("C-BBBB2222", "C-AAAA1111");
        assertEquals("C-AAAA1111", resolver.decide(mailbox, mail("ann@example.test", List.of(ours), List.of(), "x"),
                MailClass.PERSONAL).reference(), "followed past a merge");
    }

    @Test
    @DisplayName("Conflicts, outsiders and tokens of another mailbox go to review; delegated domains may answer")
    void reviewCases() {
        var conflict = resolver.decide(mailbox, mail("ann@example.test", List.of("<a1@example.test>"),
                List.of("<b1@example.test>"), "x"), MailClass.PERSONAL);
        assertEquals(Outcome.REVIEW, conflict.outcome());
        assertEquals(Set.of("C-AAAA1111", "C-BBBB2222"), Set.copyOf(conflict.candidates()));

        var outsider = resolver.decide(mailbox, mail("eve@else.test", List.of("<a1@example.test>"), List.of(), "x"),
                MailClass.PERSONAL);
        assertEquals(Outcome.REVIEW, outsider.outcome());
        assertEquals("the sender is not a participant", outsider.reason());

        var delegated = resolver.decide(mailbox, mail("bob@partner.test", List.of("<a1@example.test>"), List.of(), "x"),
                MailClass.PERSONAL);
        assertEquals(Outcome.INTO, delegated.outcome());

        String elsewhere = tokens.messageId("C-ZZZZ9999", "team.test");
        assertEquals(Outcome.REVIEW, resolver.decide(mailbox, mail("ann@example.test", List.of(elsewhere), List.of(), "x"),
                MailClass.PERSONAL).outcome());
    }

    @Test
    @DisplayName("Automatic mail without a match starts nothing; personal mail starts a conversation if allowed")
    void unmatched() {
        assertEquals(Outcome.IGNORE, resolver.decide(mailbox, mail("ann@example.test", List.of(), List.of(), "Away"),
                MailClass.AUTOMATIC).outcome());
        assertEquals(Outcome.NEW, resolver.decide(mailbox, mail("new@example.test", List.of(), List.of(), "Hi"),
                MailClass.PERSONAL).outcome());
        assertEquals(Outcome.REVIEW, resolver.decide(new MailboxPolicy(1, false, List.of()),
                mail("new@example.test", List.of(), List.of(), "Hi"), MailClass.PERSONAL).outcome());
    }

    @Test
    @DisplayName("The reply token key is created once, kept sealed, and subjects get one Re: and one reference")
    void keyAndSubject() {
        tokens.messageId("C-AAAA1111", "team.test");
        assertTrue(host.records.find("mail.key", "reply-token").orElseThrow().text("sealed").startsWith("sealed:"));
        assertEquals("Re: Help [C-AAAA1111]", SubjectReference.answer("RE: Aw: Help", "C-AAAA1111", true));
        assertEquals("Re: Help [C-AAAA1111]", SubjectReference.answer("Re: Help [C-AAAA1111]", "C-AAAA1111", true));
        assertEquals("Re: Help", SubjectReference.answer("Help", "C-AAAA1111", false), "the reference can be switched off");
    }
}
