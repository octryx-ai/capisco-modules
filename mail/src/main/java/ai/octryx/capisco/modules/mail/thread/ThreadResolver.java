package ai.octryx.capisco.modules.mail.thread;

import ai.octryx.capisco.moduleapi.messaging.ConversationGateway;
import ai.octryx.capisco.modules.mail.parse.MailClass;
import ai.octryx.capisco.modules.mail.parse.ParsedMail;
import ai.octryx.capisco.modules.mail.thread.ThreadDecision.Outcome;

import java.util.*;
import java.util.function.Function;

/**
 * Finds the conversation of a received mail: a valid reply token, then In-Reply-To, then References right to left,
 * and the bracketed subject reference last. Matches stay in the scopes the mailbox reaches (itself and its routing
 * targets), the sender must be a participant or allowed by the delegated answer rule, and conflicts go to review.
 */
public final class ThreadResolver {

    static final String CHANNEL = "mail";

    private final ConversationGateway conversations;
    private final ReplyTokens tokens;

    public ThreadResolver(ConversationGateway conversations, ReplyTokens tokens) {
        this.conversations = conversations;
        this.tokens = tokens;
    }

    private record Match(String rule, String reference, long scope) {
    }

    public ThreadDecision decide(MailboxPolicy mailbox, ParsedMail mail, MailClass kind) {
        return decide(mailbox, mail, kind, List.of(mailbox.accountId()));
    }

    /** Decides within the given mailbox scopes, the receiving mailbox first. */
    public ThreadDecision decide(MailboxPolicy mailbox, ParsedMail mail, MailClass kind, List<Long> scopes) {
        List<Match> headerMatches = new ArrayList<>();
        List<String> outside = new ArrayList<>();
        List<String> answered = new ArrayList<>(mail.answeredIds());
        Collections.reverse(answered);
        for (String id : answered) {
            Optional<String> token = tokens.reference(id);
            if (token.isEmpty()) continue;
            Optional<Match> found = first(scopes, s -> conversations.resolveReference(s, token.get())
                    .map(ref -> new Match("reply token", ref, s)));
            if (found.isPresent()) headerMatches.add(found.get());
            else outside.add(token.get());
            break;
        }
        for (String id : mail.inReplyTo()) {
            if (locate(scopes, id, "In-Reply-To", headerMatches)) break;
        }
        List<String> references = new ArrayList<>(mail.references());
        Collections.reverse(references);
        for (String id : references) {
            if (locate(scopes, id, "References", headerMatches)) break;
        }
        Set<String> distinct = new LinkedHashSet<>();
        headerMatches.forEach(m -> distinct.add(m.reference()));
        if (distinct.size() > 1) {
            return new ThreadDecision(Outcome.REVIEW, null, null, "the headers lead to different conversations",
                    List.copyOf(distinct));
        }
        Optional<Match> chosen = headerMatches.stream().findFirst();
        Optional<String> subject = SubjectReference.find(mail.subject());
        if (chosen.isEmpty() && subject.isPresent()) {
            chosen = first(scopes, s -> conversations.resolveReference(s, subject.get())
                    .map(ref -> new Match("subject reference", ref, s)));
        }
        if (chosen.isEmpty() && !outside.isEmpty()) {
            return new ThreadDecision(Outcome.REVIEW, null, null,
                    "the reply token names a conversation outside this mailbox", outside);
        }
        if (chosen.isEmpty()) {
            return new ThreadDecision(Outcome.UNMATCHED, null, "no match", null, List.of());
        }
        Match match = chosen.get();
        boolean participant = conversations.participants(match.scope(), match.reference()).contains(mail.fromAddress());
        if (!participant && !mailbox.delegated(mail.fromAddress())) {
            if (kind.automatic()) {
                return new ThreadDecision(Outcome.IGNORE, match.reference(), match.rule(),
                        "automatic mail from someone who is not a participant", List.of(match.reference()));
            }
            return new ThreadDecision(Outcome.REVIEW, null, match.rule(), "the sender is not a participant",
                    List.of(match.reference()));
        }
        String note = subject.filter(s -> !s.equals(match.reference())
                        && first(scopes, sc -> conversations.resolveReference(sc, s)).map(r -> !r.equals(match.reference()))
                        .orElse(false))
                .map(s -> "the header match wins over subject reference " + s).orElse(null);
        return new ThreadDecision(Outcome.INTO, match.reference(), match.rule(), note, List.of(match.reference()),
                match.scope());
    }

    private boolean locate(List<Long> scopes, String id, String rule, List<Match> into) {
        boolean found = false;
        for (long scope : scopes) {
            for (String ref : conversations.locate(scope, CHANNEL, id)) {
                into.add(new Match(rule, ref, scope));
                found = true;
            }
        }
        return found;
    }

    private static <T> Optional<T> first(List<Long> scopes, Function<Long, Optional<T>> lookup) {
        for (long scope : scopes) {
            Optional<T> found = lookup.apply(scope);
            if (found.isPresent()) return found;
        }
        return Optional.empty();
    }
}
