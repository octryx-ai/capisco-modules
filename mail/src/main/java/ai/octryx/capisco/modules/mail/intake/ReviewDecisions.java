package ai.octryx.capisco.modules.mail.intake;

import ai.octryx.capisco.moduleapi.messaging.AppendResult;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.modules.mail.MailSettings;
import ai.octryx.capisco.modules.mail.parse.MailClass;
import ai.octryx.capisco.modules.mail.parse.MailClassifier;
import ai.octryx.capisco.modules.mail.parse.MimeLimitException;
import ai.octryx.capisco.modules.mail.parse.MimeReader;
import ai.octryx.capisco.modules.mail.parse.ParsedMail;
import ai.octryx.capisco.modules.mail.store.ReviewQueue;
import ai.octryx.capisco.modules.mail.store.Values;
import ai.octryx.capisco.modules.mail.thread.MailboxPolicy;

import java.util.Map;
import java.util.NoSuchElementException;

/**
 * What a person decides for mail under review: into a named conversation of the mailbox, into a new one, or
 * discarded. The decision is recorded; placed personal mail starts the "mail received" workflows like any other.
 */
public final class ReviewDecisions {

    private final ReviewQueue review;
    private final IntakeLog intake;
    private final MailPlacement placement;
    private final MimeReader reader;

    public ReviewDecisions(ReviewQueue review, IntakeLog intake, MailPlacement placement, MailSettings settings) {
        this.review = review;
        this.intake = intake;
        this.placement = placement;
        this.reader = new MimeReader(settings);
    }

    /** Places the mail; {@code reference} null starts a new conversation. Returns the conversation reference. */
    public String place(String intakeKey, String reference, String username) {
        StoredRecord item = openItem(intakeKey);
        long account = Values.longNumber(item.data(), "account", -1);
        StoredRecord delivery = intake.find(account, intakeKey).orElseThrow(() -> new NoSuchElementException("Delivery gone"));
        byte[] raw = IntakeLog.raw(delivery);
        if (raw == null) throw new IllegalArgumentException("The delivery's content is no longer kept");
        ParsedMail mail;
        try {
            mail = reader.read(raw);
        } catch (MimeLimitException e) {
            throw new IllegalArgumentException("This message cannot be placed: " + e.getMessage());
        }
        Mailbox mailbox = new Mailbox(account, item.tenantId(), Values.optionalLong(item.data(), "workspace"),
                new MailboxPolicy(account, true, java.util.List.of()));
        String messageId = Values.text(delivery.data(), "messageId",
                mail.messageId() != null ? mail.messageId() : "<" + mail.sha256().substring(0, 32) + "@intake.invalid>");
        AppendResult result = placement.append(mailbox, mail, messageId, reference, intakeKey);
        MailClass kind = MailClassifier.classify(mail);
        placement.fire(mailbox, mail, kind, messageId, result, intakeKey);
        intake.finish(account, delivery, "APPENDED", Map.of("reference", result.conversationReference(),
                "decidedBy", username), false);
        review.close(item, "placed in " + result.conversationReference(), username);
        return result.conversationReference();
    }

    public void discard(String intakeKey, String username) {
        StoredRecord item = openItem(intakeKey);
        long account = Values.longNumber(item.data(), "account", -1);
        intake.find(account, intakeKey).ifPresent(d -> intake.finish(account, d, "DISCARDED",
                Map.of("decidedBy", username), false));
        review.close(item, "discarded", username);
    }

    private StoredRecord openItem(String intakeKey) {
        StoredRecord item = review.find(intakeKey).orElseThrow(() -> new NoSuchElementException("Unknown review item"));
        if (!ReviewQueue.OPEN.equals(item.state())) throw new IllegalArgumentException("This item was decided already");
        return item;
    }
}
