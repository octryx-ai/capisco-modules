package ai.octryx.capisco.modules.mail.intake;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.modules.mail.quarantine.Quarantine;
import ai.octryx.capisco.modules.mail.store.Values;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * What a person decides for held mail: release it (suspicious mail as it is or without its files, oversized or broken
 * mail read as plain text) or discard it. A released delivery runs through intake again, without the danger check.
 */
public final class QuarantineDecisions {

    private final Quarantine quarantine;
    private final IntakeLog intake;
    private final IntakeProcessor processor;
    private final Mailboxes mailboxes;

    public QuarantineDecisions(Quarantine quarantine, IntakeLog intake, IntakeProcessor processor, Mailboxes mailboxes) {
        this.quarantine = quarantine;
        this.intake = intake;
        this.processor = processor;
        this.mailboxes = mailboxes;
    }

    /** The release modes a held item allows. */
    public static Set<String> modes(Quarantine.Reason reason) {
        return reason == Quarantine.Reason.SUSPICIOUS
                ? Set.of(IntakeProcessor.RELEASE_AS_IS, IntakeProcessor.RELEASE_WITHOUT_FILES)
                : Set.of(IntakeProcessor.RELEASE_DEGRADED);
    }

    /** Releases the item; returns what happened, e.g. the processing result or that the mail is fetched again. */
    public String release(String intakeKey, String mode, String username) {
        StoredRecord item = openItem(intakeKey);
        Quarantine.Reason reason = Quarantine.Reason.valueOf(Values.text(item.data(), "reason"));
        if (!modes(reason).contains(mode)) {
            throw new IllegalArgumentException(reason == Quarantine.Reason.SUSPICIOUS
                    ? "Suspicious mail is released as it is or without its files"
                    : "Mail that is too large or unreadable is released as plain text");
        }
        long account = Values.longNumber(item.data(), "account", -1);
        Mailbox mailbox = mailboxes.find(account).orElseThrow(() -> new NoSuchElementException("The mailbox is gone"));
        StoredRecord delivery = intake.find(account, intakeKey)
                .orElseThrow(() -> new NoSuchElementException("The delivery is no longer kept"));
        if (IntakeLog.raw(delivery) == null) {
            intake.requestFetch(account, delivery, mode);
            quarantine.close(item, "fetching again as " + mode, username);
            return "The next poll fetches the mail again and reads it as plain text";
        }
        quarantine.close(item, "released " + mode, username);
        IntakeProcessor.Result result = processor.process(mailbox, intake.requeue(account, delivery, mode));
        return "Released: " + result.name().toLowerCase(java.util.Locale.ROOT);
    }

    public void discard(String intakeKey, String username) {
        StoredRecord item = openItem(intakeKey);
        long account = Values.longNumber(item.data(), "account", -1);
        intake.find(account, intakeKey).ifPresent(d -> intake.finish(account, d, "DISCARDED",
                Map.of("decidedBy", username), false));
        quarantine.close(item, "discarded", username);
    }

    private StoredRecord openItem(String intakeKey) {
        StoredRecord item = quarantine.find(intakeKey).orElseThrow(() -> new NoSuchElementException("Unknown item"));
        if (!Quarantine.OPEN.equals(item.state())) throw new IllegalArgumentException("This item was decided already");
        return item;
    }
}
