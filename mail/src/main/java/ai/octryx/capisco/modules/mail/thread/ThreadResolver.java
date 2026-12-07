package ai.octryx.capisco.modules.mail.thread;

import ai.octryx.capisco.moduleapi.messaging.ConversationGateway;
import ai.octryx.capisco.modules.mail.parse.MailClass;
import ai.octryx.capisco.modules.mail.parse.ParsedMail;
import ai.octryx.capisco.modules.mail.thread.ThreadDecision.Outcome;

import java.util.*;

/**
 * Finds the conversation of a received mail: a valid reply token, then In-Reply-To, then References right to left,
 * and the bracketed subject reference last. Matches stay in the mailbox's tenant and workspace, the sender must be a
 * participant or allowed by the delegated answer rule, and conflicts go to review.
 */
public final class ThreadResolver {

    static final String CHANNEL = "mail";

    private final ConversationGateway conversations;
    private final ReplyTokens tokens;

    public ThreadResolver(ConversationGateway conversations, ReplyTokens tokens) {
        this.conversations = conversations;
        this.tokens = tokens;
    }

    private record Match(String rule, String reference) {
    }

    public ThreadDecision decide(MailboxPolicy mailbox, ParsedMail mail, MailClass kind) {
        long account = mailbox.accountId();
        List<Match> headerMatches = new ArrayList<>();
        List<String> outside = new ArrayList<>();
        List<String> answered = new ArrayList<>(mail.answeredIds());
        Collections.reverse(answered);
        for (String id : answered) {
            Optional<String> token = tokens.reference(id);
            if (token.isEmpty()) continue;
            Optional<String> current = conversations.resolveReference(account, token.get());
            if (current.isPresent()) headerMatches.add(new Match("reply token", current.get()));
            else outside.add(token.get());
            break;
        }
        for (String id : mail.inReplyTo()) {
            List<String> found = conversations.locate(account, CHANNEL, id);
            found.forEach(ref -> headerMatches.add(new Match("In-Reply-To", ref)));
            if (!found.isEmpty()) break;
        }
        List<String> references = new ArrayList<>(mail.references());
        Collections.reverse(references);
        for (String id : references) {
            List<String> found = conversations.locate(account, CHANNEL, id);
            found.forEach(ref -> headerMatches.add(new Match("References", ref)));
            if (!found.isEmpty()) break;
        }
        Set<String> distinct = new LinkedHashSet<>();
        headerMatches.forEach(m -> distinct.add(m.reference()));
        if (distinct.size() > 1) {
            return new ThreadDecision(Outcome.REVIEW, null, null, "the headers lead to different conversations",
                    List.copyOf(distinct));
        }
        Optional<Match> chosen = headerMatches.stream().findFirst();
        if (chosen.isEmpty()) {
            chosen = SubjectReference.find(mail.subject()).flatMap(ref -> conversations.resolveReference(account, ref))
                    .map(ref -> new Match("subject reference", ref));
        }
        if (chosen.isEmpty() && !outside.isEmpty()) {
            return new ThreadDecision(Outcome.REVIEW, null, null, "the reply token names a conversation outside this mailbox",
                    outside);
        }
        if (chosen.isEmpty()) {
            if (kind.automatic()) {
                return new ThreadDecision(Outcome.IGNORE, null, null, "automatic mail without a matching conversation",
                        List.of());
            }
            return mailbox.allowNew() ? new ThreadDecision(Outcome.NEW, null, "no match", null, List.of())
                    : new ThreadDecision(Outcome.REVIEW, null, null, "this mailbox starts no new conversations", List.of());
        }
        Match match = chosen.get();
        boolean participant = conversations.participants(account, match.reference()).contains(mail.fromAddress());
        if (!participant && !mailbox.delegated(mail.fromAddress())) {
            if (kind.automatic()) {
                return new ThreadDecision(Outcome.IGNORE, match.reference(), match.rule(),
                        "automatic mail from someone who is not a participant", List.of(match.reference()));
            }
            return new ThreadDecision(Outcome.REVIEW, null, match.rule(), "the sender is not a participant",
                    List.of(match.reference()));
        }
        String note = SubjectReference.find(mail.subject()).filter(s -> !s.equals(match.reference())
                && conversations.resolveReference(account, s).map(r -> !r.equals(match.reference())).orElse(false))
                .map(s -> "the header match wins over subject reference " + s).orElse(null);
        return new ThreadDecision(Outcome.INTO, match.reference(), match.rule(), note, List.of(match.reference()));
    }
}
