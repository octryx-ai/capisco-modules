package ai.octryx.capisco.modules.mail.intake;

import ai.octryx.capisco.moduleapi.messaging.AppendResult;
import ai.octryx.capisco.moduleapi.messaging.ConversationGateway;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.modules.mail.MailProtection;
import ai.octryx.capisco.modules.mail.parse.*;
import ai.octryx.capisco.modules.mail.quarantine.Quarantine;
import ai.octryx.capisco.modules.mail.quarantine.SuspicionCheck;
import ai.octryx.capisco.modules.mail.route.MailRouter;
import ai.octryx.capisco.modules.mail.route.RouteDecision;
import ai.octryx.capisco.modules.mail.store.*;
import ai.octryx.capisco.modules.mail.thread.ThreadDecision;
import ai.octryx.capisco.modules.mail.thread.ThreadResolver;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Processes stored deliveries, repeatably: parse under limits (else quarantine), recognise own mail and duplicates,
 * classify, check for danger, thread within the mailbox's scopes, route what answers nothing, then place.
 */
public final class IntakeProcessor {

    /** What processing a delivery did. */
    public enum Result { APPENDED, DUPLICATE, IGNORED, REPORT, REVIEW, QUARANTINED, FAILED, SKIPPED }

    /** How a person released a held delivery: as it is, without its files, or read as plain text. */
    public static final String RELEASE_AS_IS = "as-is";
    public static final String RELEASE_WITHOUT_FILES = "without-files";
    public static final String RELEASE_DEGRADED = "degraded";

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
    private final MailRouter router;
    private final Quarantine quarantine;
    private final LoopGuard guard;
    private final MailProtection limits;

    public IntakeProcessor(IntakeLog intake, MimeReader reader, ThreadResolver resolver, MailPlacement placement,
                           DeliveryReports reports, MessageIndex index, ReviewQueue review, Diagnostics diagnostics,
                           SendThrottle throttle, ConversationGateway conversations, MailRouter router,
                           Quarantine quarantine, LoopGuard guard, MailProtection limits) {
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
        this.router = router;
        this.quarantine = quarantine;
        this.guard = guard;
        this.limits = limits;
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
        String release = Values.text(record.data(), "release");
        byte[] raw = IntakeLog.raw(record);
        ParsedMail mail;
        try {
            if (raw == null) throw new MimeLimitException(MimeLimitException.Kind.BROKEN, "The delivery has no content");
            mail = RELEASE_DEGRADED.equals(release) ? reader.readDegraded(raw) : reader.read(raw);
            if (RELEASE_WITHOUT_FILES.equals(release)) mail = mail.withoutAttachments();
        } catch (MimeLimitException e) {
            diagnostics.record(Diagnostics.Kind.PARSE, mailbox.accountId(), null, record.key(), "held", e.getMessage());
            Quarantine.Reason reason = e.kind() == MimeLimitException.Kind.OVERSIZED ? Quarantine.Reason.OVERSIZED
                    : Quarantine.Reason.BROKEN;
            quarantine.hold(mailbox, record.key(), reason, e.getMessage(), null, null, raw == null ? 0 : raw.length);
            intake.finish(mailbox.accountId(), record, Result.QUARANTINED.name(), Map.of("detail", e.getMessage()), true);
            return Result.QUARANTINED;
        }
        String messageId = mail.messageId() != null ? mail.messageId()
                : "<" + mail.sha256().substring(0, 32) + "@intake.invalid>";
        Classification classification = MailClassifier.explain(mail);
        MailClass kind = classification.kind();
        diagnostics.record(Diagnostics.Kind.PARSE, mailbox.accountId(), mail.subject(), messageId,
                classification.describe(), mail.attachments().size() + " files, " + mail.bodyText().length() + " characters");
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("messageId", messageId);
        facts.put("class", kind.name());
        if (classification.signal() != null) facts.put("signal", classification.signal());
        facts.put("from", mail.fromAddress());
        facts.put("subject", mail.subject());

        if (index.sent(messageId).isPresent()) return done(mailbox, record, Result.IGNORED, facts, "our own message");
        Optional<StoredRecord> known = index.received(mailbox.tenantId(), mailbox.accountId(), messageId);
        if (known.isPresent()) return known(mailbox, record, mail, kind, messageId, known.get(), facts);
        List<Long> scopes = router.scopes(mailbox);
        if (resumed) {
            for (long scope : scopes) {
                List<String> holding = conversations.locate(scope, MailPlacement.CHANNEL, messageId);
                if (holding.size() != 1) continue;
                AppendResult again = placement.append(mailbox, scope, mail, messageId, holding.getFirst(), record.key());
                fire(mailbox, scope, mail, kind, messageId, again, record.key(), facts);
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
        if (release == null) {
            Optional<String> suspicion = SuspicionCheck.inspect(mail, mailbox.policy(), limits);
            if (suspicion.isPresent()) {
                quarantine.hold(mailbox, record.key(), Quarantine.Reason.SUSPICIOUS, suspicion.get(), mail.fromAddress(),
                        mail.subject(), raw.length);
                facts.put("detail", suspicion.get());
                intake.finish(mailbox.accountId(), record, Result.QUARANTINED.name(), facts, true);
                return Result.QUARANTINED;
            }
        }
        ThreadDecision decision = resolver.decide(mailbox.policy(), mail, kind, scopes);
        diagnostics.record(Diagnostics.Kind.THREAD, mailbox.accountId(), mail.subject(), messageId,
                decision.outcome().name(), decision.describe());
        facts.put("decision", decision.describe());
        return switch (decision.outcome()) {
            case IGNORE -> done(mailbox, record, Result.IGNORED, facts, decision.reason());
            case REVIEW -> toReview(mailbox, record, mail, decision.reason(), decision.candidates(), facts);
            case INTO -> {
                long scope = decision.accountId() == null ? mailbox.accountId() : decision.accountId();
                yield place(mailbox, scope, record, mail, kind, messageId, decision.reference(), null, facts);
            }
            case UNMATCHED -> routed(mailbox, record, mail, classification, messageId, facts);
        };
    }

    /** Mail that answers nothing known: the routing rules decide where a new conversation starts, if any. */
    private Result routed(Mailbox mailbox, StoredRecord record, ParsedMail mail, Classification classification,
                          String messageId, Map<String, Object> facts) {
        RouteDecision route = router.route(mailbox, mail, classification);
        diagnostics.record(Diagnostics.Kind.ROUTE, mailbox.accountId(), mail.subject(), messageId,
                route.outcome().name(), route.describe());
        facts.put("route", route.describe(placement::mailboxName));
        return switch (route.outcome()) {
            case IGNORE -> done(mailbox, record, Result.IGNORED, facts, route.reason());
            case REVIEW -> toReview(mailbox, record, mail, route.reason(), List.of(), facts);
            case PLACE -> place(mailbox, route.targetAccount(), record, mail, classification.kind(), messageId, null,
                    noteworthy(mailbox, route) ? "Routing: " + route.describe(placement::mailboxName) : null, facts);
        };
    }

    /** The history notes routing only when a rule or a default target decided, or a simulated rule had something to say. */
    private static boolean noteworthy(Mailbox mailbox, RouteDecision route) {
        return route.ruleId() != null || !route.simulated().isEmpty()
                || !java.util.Objects.equals(route.targetAccount(), mailbox.accountId());
    }

    private Result place(Mailbox mailbox, long scope, StoredRecord record, ParsedMail mail, MailClass kind,
                         String messageId, String reference, String note, Map<String, Object> facts) {
        AppendResult result = placement.append(mailbox, scope, mail, messageId, reference, record.key());
        facts.put("reference", result.conversationReference());
        facts.put("entryId", result.entryId());
        if (scope != mailbox.accountId()) facts.put("scope", scope);
        if (note != null) placement.note(scope, result.conversationReference(), "mail.routing", note);
        fire(mailbox, scope, mail, kind, messageId, result, record.key(), facts);
        return done(mailbox, record, Result.APPENDED, facts, null);
    }

    /** Starts workflows for personal mail unless its sender floods the mailbox; then the history says why not. */
    private void fire(Mailbox mailbox, long scope, ParsedMail mail, MailClass kind, String messageId,
                      AppendResult result, String intakeKey, Map<String, Object> facts) {
        if (kind == MailClass.PERSONAL) {
            LoopGuard.Verdict verdict = guard.inbound(mailbox.accountId(), mail.fromAddress());
            if (!verdict.allowed()) {
                String text = "Workflows not started: " + verdict.reason() + "; paused until " + verdict.until();
                facts.put("workflows", text);
                if (verdict.startedCooldown()) {
                    diagnostics.record(Diagnostics.Kind.LOOP, mailbox.accountId(), mail.subject(), messageId,
                            "cool-down", text);
                }
                placement.note(scope, result.conversationReference(), "mail.loop-protection", text);
                return;
            }
        }
        placement.fire(scope, mail, kind, messageId, result, intakeKey);
    }

    /** A message id seen before in this tenant: the same delivery resumed, a copy, or a collision. */
    private Result known(Mailbox mailbox, StoredRecord record, ParsedMail mail, MailClass kind, String messageId,
                         StoredRecord seen, Map<String, Object> facts) {
        String reference = Values.text(seen.data(), "reference");
        facts.put("reference", reference);
        if (record.key().equals(Values.text(seen.data(), "intake"))) {
            long scope = Values.longNumber(seen.data(), "scope", mailbox.accountId());
            AppendResult result = new AppendResult(reference, Values.text(seen.data(), "entryId"), false, true);
            placement.fire(scope, mail, kind, messageId, result, record.key());
            return done(mailbox, record, Result.APPENDED, facts, "finished after an interruption");
        }
        String fingerprint = Values.text(seen.data(), "fingerprint");
        if (mail.sha256().equals(Values.text(seen.data(), "sha256"))
                || (fingerprint != null && fingerprint.equals(mail.trace().fingerprint()))) {
            return done(mailbox, record, Result.DUPLICATE, facts, "the same message was delivered before");
        }
        return toReview(mailbox, record, mail, "the Message-ID was used before for different content",
                reference == null ? List.of() : List.of(reference), facts);
    }

    private Result toReview(Mailbox mailbox, StoredRecord record, ParsedMail mail, String reason,
                            List<String> candidates, Map<String, Object> facts) {
        review.add(mailbox.accountId(), mailbox.tenantId(), mailbox.workspaceId(), record.key(), reason,
                mail.fromAddress(), mail.subject(), candidates);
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
