package ai.octryx.capisco.modules.mail.quarantine;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.modules.mail.intake.Mailbox;
import ai.octryx.capisco.modules.mail.store.MailCollections;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Received mail held for a person instead of being placed: too large, broken or suspicious, one item per intake
 * key. Holding the same delivery again reopens it, and nothing here reaches the sender.
 */
public final class Quarantine {

    /** Why a mail is held. */
    public enum Reason { OVERSIZED, BROKEN, SUSPICIOUS }

    public static final String OPEN = "OPEN";
    public static final String DONE = "DONE";

    private final ModuleRecords records;
    private final Clock clock;

    public Quarantine(ModuleRecords records, Clock clock) {
        this.records = records;
        this.clock = clock;
    }

    public void hold(Mailbox mailbox, String intakeKey, Reason reason, String detail, String from, String subject,
                     long size) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("account", mailbox.accountId());
        if (mailbox.workspaceId() != null) data.put("workspace", mailbox.workspaceId());
        data.put("intake", intakeKey);
        data.put("reason", reason.name());
        data.put("detail", detail);
        if (from != null) data.put("from", from);
        if (subject != null) data.put("subject", subject);
        data.put("size", size);
        data.put("at", clock.instant().toString());
        records.put(MailCollections.QUARANTINE, intakeKey, mailbox.tenantId(), OPEN, data);
    }

    public List<StoredRecord> open() {
        return records.list(MailCollections.QUARANTINE, OPEN, 300);
    }

    public Optional<StoredRecord> find(String intakeKey) {
        return records.find(MailCollections.QUARANTINE, intakeKey);
    }

    public void close(StoredRecord item, String outcome, String by) {
        Map<String, Object> data = new LinkedHashMap<>(item.data());
        data.put("outcome", outcome);
        data.put("decidedBy", by);
        data.put("decidedAt", clock.instant().toString());
        records.put(MailCollections.QUARANTINE, item.key(), item.tenantId(), DONE, data);
    }
}
