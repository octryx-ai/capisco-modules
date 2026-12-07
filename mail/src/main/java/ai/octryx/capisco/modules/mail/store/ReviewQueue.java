package ai.octryx.capisco.modules.mail.store;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Received mail the module did not place on its own: conflicting matches, a sender who is not a participant, an
 * unmatched delivery report, an unreadable message. Nothing here is acknowledged to the sender.
 */
public final class ReviewQueue {

    public static final String OPEN = "OPEN";
    public static final String DONE = "DONE";

    private final ModuleRecords records;
    private final Clock clock;

    public ReviewQueue(ModuleRecords records, Clock clock) {
        this.records = records;
        this.clock = clock;
    }

    /** Puts a delivery under review; the intake key identifies it, so a repeated decision changes nothing. */
    public void add(long accountId, Long tenantId, Long workspaceId, String intakeKey, String reason, String from,
                    String subject, List<String> candidates) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("account", accountId);
        if (workspaceId != null) data.put("workspace", workspaceId);
        data.put("intake", intakeKey);
        data.put("reason", reason);
        data.put("from", from);
        data.put("subject", subject);
        data.put("candidates", candidates);
        data.put("at", clock.instant().toString());
        records.insert(MailCollections.REVIEW, intakeKey, tenantId, OPEN, data);
    }

    public List<StoredRecord> open() {
        return records.list(MailCollections.REVIEW, OPEN, 300);
    }

    public Optional<StoredRecord> find(String intakeKey) {
        return records.find(MailCollections.REVIEW, intakeKey);
    }

    public void close(StoredRecord item, String outcome, String by) {
        Map<String, Object> data = new LinkedHashMap<>(item.data());
        data.put("outcome", outcome);
        data.put("decidedBy", by);
        data.put("decidedAt", clock.instant().toString());
        records.put(MailCollections.REVIEW, item.key(), item.tenantId(), DONE, data);
    }
}
