package ai.octryx.capisco.modules.mail.intake;

import ai.octryx.capisco.moduleapi.messaging.AppendResult;
import ai.octryx.capisco.moduleapi.messaging.ConversationGateway;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.modules.mail.parse.*;
import ai.octryx.capisco.modules.mail.store.*;
import ai.octryx.capisco.modules.mail.thread.ThreadDecision;
import ai.octryx.capisco.modules.mail.thread.ThreadResolver;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Processes stored deliveries, repeatably: parse under limits, recognise own mail and duplicates, classify, then
 * report, ignore, review or place. A delivery interrupted by a restart is finished without a second entry.
 */
public final class IntakeProcessor {

    /** What processing a delivery did. */
    public enum Result { APPENDED, DUPLICATE, IGNORED, REPORT, REVIEW, FAILED, SKIPPED }

    private final IntakeLog intake;
    private final MimeReader reader;
    private final ThreadResolver resolver;
    private final MailPlacement placement;
    private final DeliveryReports reports;
    private final MessageIndex index;
    private final ReviewQueue review;
    private final Diagnostics diagnostics;
    private final SendThrottle throttle;
    private final ConversationGateway conversations;

    public IntakeProcessor(IntakeLog intake, MimeReader reader, ThreadResolver resolver, MailPlacement placement,
                           DeliveryReports reports, MessageIndex index, ReviewQueue review, Diagnostics diagnostics,
                           SendThrottle throttle, ConversationGateway conversations) {
        this.intake = intake;
        this.reader = reader;
        this.resolver = resolver;
        this.placement = placement;
        this.reports = reports;
        this.index = index;
        this.review = review;
        this.diagnostics = diagnostics;
        this.throttle = throttle;
        this.conversations = conversations;
    }

    /** Processes what is pending for the mailbox, oldest first; returns how many were placed. */
    public int processPending(Mailbox mailbox, int limit) {
        int placed = 0;
        for (StoredRecord record : intake.pending(mailbox.accountId(), limit)) {
            if (process(mailbox, record) == Result.APPENDED) placed++;
        }
        return placed;
    }

    public Result process(Mailbox mailbox, StoredRecord stored) {
        boolean resumed = IntakeLog.PROCESSING.equals(stored.state());
        Optional<StoredRecord> claimed = intake.claim(mailbox.accountId(), stored);
        if (claimed.isEmpty()) return Result.SKIPPED;
        StoredRecord record = claimed.get();
        byte[] raw = IntakeLog.raw(record);
        ParsedMail mail;
        try {
            if (raw == null) throw new MimeLimitException("The delivery has no content");
            mail = reader.read(raw);
        } catch (MimeLimitException e) {
            diagnostics.record(Diagnostics.Kind.PARSE, mailbox.accountId(), null, record.key(), "failed", e.getMessage());
            review.add(mailbox.accountId(), mailbox.tenantId(), mailbox.workspaceId(), record.key(), "unreadable: " + e.getMessage(), null, null,
                    List.of());
            intake.finish(mailbox.accountId(), record, "FAILED", Map.of("detail", e.getMessage()), true);
            return Result.FAILED;
        }
        String messageId = mail.messageId() != null ? mail.messageId()
                : "<" + mail.sha256().substring(0, 32) + "@intake.invalid>";
        MailClass kind = MailClassifier.classify(mail);
        diagnostics.record(Diagnostics.Kind.PARSE, mailbox.accountId(), mail.subject(), messageId, kind.name(),
                mail.attachments().size() + " files, " + mail.bodyText().length() + " characters");
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("messageId", messageId);
        facts.put("class", kind.name());
        facts.put("from", mail.fromAddress());
        facts.put("subject", mail.subject());

        if (index.sent(messageId).isPresent()) return done(mailbox, record, Result.IGNORED, facts, "our own message");
        Optional<StoredRecord> known = index.received(mailbox.accountId(), messageId);
        if (known.isPresent()) return known(mailbox, record, mail, kind, messageId, known.get(), facts);
        if (resumed) {
            List<String> holding = conversations.locate(mailbox.accountId(), MailPlacement.CHANNEL, messageId);
            if (holding.size() == 1) {
                AppendResult again = placement.append(mailbox, mail, messageId, holding.getFirst(), record.key());
                placement.fire(mailbox, mail, kind, messageId, again, record.key());
                facts.put("reference", again.conversationReference());
                return done(mailbox, record, Result.APPENDED, facts, "finished after an interruption");
            }
        }
        if (kind == MailClass.DELIVERY_REPORT) {
            DeliveryReports.Outcome outcome = reports.handle(mailbox, mail.deliveryReport());
            facts.put("detail", outcome.detail());
            if (!outcome.matched()) return toReview(mailbox, record, mail, outcome.detail(), List.of(), facts);
            facts.put("reference", outcome.reference());
            return done(mailbox, record, Result.REPORT, facts, null);
        }
        if (kind.automatic()) throttle.automaticFrom(mail.fromAddress());
        else throttle.personalFrom(mail.fromAddress());
        ThreadDecision decision = resolver.decide(mailbox.policy(), mail, kind);
        diagnostics.record(Diagnostics.Kind.THREAD, mailbox.accountId(), mail.subject(), messageId,
                decision.outcome().name(), decision.describe());
        facts.put("decision", decision.describe());
        return switch (decision.outcome()) {
            case IGNORE -> done(mailbox, record, Result.IGNORED, facts, decision.reason());
            case REVIEW -> toReview(mailbox, record, mail, decision.reason(), decision.candidates(), facts);
            case INTO, NEW -> {
                AppendResult result = placement.append(mailbox, mail, messageId, decision.reference(), record.key());
                facts.put("reference", result.conversationReference());
                facts.put("entryId", result.entryId());
                placement.fire(mailbox, mail, kind, messageId, result, record.key());
                yield done(mailbox, record, Result.APPENDED, facts, null);
            }
        };
    }

    /** A message id seen before in this mailbox: the same delivery resumed, a copy, or a collision. */
    private Result known(Mailbox mailbox, StoredRecord record, ParsedMail mail, MailClass kind, String messageId,
                         StoredRecord seen, Map<String, Object> facts) {
        String reference = Values.text(seen.data(), "reference");
        facts.put("reference", reference);
        if (record.key().equals(Values.text(seen.data(), "intake"))) {
            AppendResult result = new AppendResult(reference, Values.text(seen.data(), "entryId"), false, true);
            placement.fire(mailbox, mail, kind, messageId, result, record.key());
            return done(mailbox, record, Result.APPENDED, facts, "finished after an interruption");
        }
        if (mail.sha256().equals(Values.text(seen.data(), "sha256"))) {
            return done(mailbox, record, Result.DUPLICATE, facts, "the same message was delivered before");
        }
        return toReview(mailbox, record, mail, "the Message-ID was used before for different content",
                reference == null ? List.of() : List.of(reference), facts);
    }

    private Result toReview(Mailbox mailbox, StoredRecord record, ParsedMail mail, String reason,
                            List<String> candidates, Map<String, Object> facts) {
        review.add(mailbox.accountId(), mailbox.tenantId(), mailbox.workspaceId(), record.key(), reason, mail.fromAddress(), mail.subject(),
                candidates);
        facts.put("detail", reason);
        intake.finish(mailbox.accountId(), record, Result.REVIEW.name(), facts, true);
        return Result.REVIEW;
    }

    private Result done(Mailbox mailbox, StoredRecord record, Result result, Map<String, Object> facts, String detail) {
        if (detail != null) facts.put("detail", detail);
        intake.finish(mailbox.accountId(), record, result.name(), facts, false);
        return result;
    }
}
