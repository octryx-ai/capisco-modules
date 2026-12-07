package ai.octryx.capisco.modules.mail.intake;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.modules.mail.store.MailCollections;

import java.time.Clock;
import java.util.*;

/**
 * The durable intake: one record per delivery, unique per tenant, mailbox, folder, UIDVALIDITY and UID, stored before
 * the read cursor moves. Raw content stays only until the delivery is placed (or decided after review).
 */
public final class IntakeLog {

    public static final String RECEIVED = "RECEIVED";
    public static final String PROCESSING = "PROCESSING";
    public static final String DONE = "DONE";
    public static final String REFETCH = "REFETCH";

    private final ModuleRecords records;
    private final Clock clock;

    public IntakeLog(ModuleRecords records, Clock clock) {
        this.records = records;
        this.clock = clock;
    }

    public static String key(Long tenantId, long accountId, String folder, long uidValidity, long uid) {
        return "t" + (tenantId == null ? "-" : tenantId) + "/a" + accountId + "/" + folder + "/" + uidValidity + "/" + uid;
    }

    /** Stores a delivery once; false when it was stored before (a repeated fetch). */
    public boolean receive(Mailbox mailbox, String folder, long uidValidity, long uid, byte[] raw) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("folder", folder);
        data.put("uidValidity", uidValidity);
        data.put("uid", uid);
        data.put("size", raw.length);
        data.put("receivedAt", clock.instant().toString());
        data.put("raw", Base64.getEncoder().encodeToString(raw));
        return records.insert(MailCollections.intake(mailbox.accountId()),
                key(mailbox.tenantId(), mailbox.accountId(), folder, uidValidity, uid), mailbox.tenantId(), RECEIVED, data);
    }

    /** Records a delivery that is too large to keep, so it is visible and never fetched again. */
    public boolean refuse(Mailbox mailbox, String folder, long uidValidity, long uid, long size, String reason) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("folder", folder);
        data.put("uidValidity", uidValidity);
        data.put("uid", uid);
        data.put("size", size);
        data.put("outcome", "REFUSED");
        data.put("detail", reason);
        data.put("receivedAt", clock.instant().toString());
        return records.insert(MailCollections.intake(mailbox.accountId()),
                key(mailbox.tenantId(), mailbox.accountId(), folder, uidValidity, uid), mailbox.tenantId(), DONE, data);
    }

    /** Puts a stored delivery back for processing, e.g. released from quarantine with a reading mode. */
    public StoredRecord requeue(long accountId, StoredRecord record, String release) {
        Map<String, Object> data = new LinkedHashMap<>(record.data());
        data.remove("outcome");
        data.put("release", release);
        records.put(MailCollections.intake(accountId), record.key(), record.tenantId(), RECEIVED, data);
        return find(accountId, record.key()).orElseThrow();
    }

    /** Asks the next poll to fetch a refused delivery again, e.g. after the size limit was raised. */
    public void requestFetch(long accountId, StoredRecord record, String release) {
        Map<String, Object> data = new LinkedHashMap<>(record.data());
        data.put("release", release);
        records.put(MailCollections.intake(accountId), record.key(), record.tenantId(), REFETCH, data);
    }

    public List<StoredRecord> fetchRequests(long accountId) {
        return records.list(MailCollections.intake(accountId), REFETCH, 20);
    }

    /** Stores the content of a delivery fetched again. */
    public void refetched(Mailbox mailbox, StoredRecord record, byte[] raw) {
        Map<String, Object> data = new LinkedHashMap<>(record.data());
        data.remove("outcome");
        data.remove("detail");
        data.put("size", raw.length);
        data.put("raw", Base64.getEncoder().encodeToString(raw));
        records.put(MailCollections.intake(mailbox.accountId()), record.key(), record.tenantId(), RECEIVED, data);
    }

    /** Deliveries not finished yet, including those interrupted by a restart; oldest first. */
    public List<StoredRecord> pending(long accountId, int limit) {
        List<StoredRecord> out = new ArrayList<>(records.list(MailCollections.intake(accountId), PROCESSING, limit));
        out.addAll(records.list(MailCollections.intake(accountId), RECEIVED, limit));
        return out;
    }

    public Optional<StoredRecord> find(long accountId, String key) {
        return records.find(MailCollections.intake(accountId), key);
    }

    /** Claims a delivery for processing; false when another worker changed it first. */
    public Optional<StoredRecord> claim(long accountId, StoredRecord record) {
        Map<String, Object> data = new LinkedHashMap<>(record.data());
        data.put("attempts", ((Number) data.getOrDefault("attempts", 0)).intValue() + 1);
        boolean claimed = records.replace(MailCollections.intake(accountId), record.key(), record.version(), PROCESSING,
                data);
        return claimed ? find(accountId, record.key()) : Optional.empty();
    }

    /** Finishes a delivery with an outcome; the raw content is dropped unless it waits for review. */
    public void finish(long accountId, StoredRecord record, String outcome, Map<String, Object> facts, boolean keepRaw) {
        Map<String, Object> data = new LinkedHashMap<>(record.data());
        if (!keepRaw) data.remove("raw");
        data.putAll(facts);
        data.put("outcome", outcome);
        data.put("finishedAt", clock.instant().toString());
        records.put(MailCollections.intake(accountId), record.key(), record.tenantId(), DONE, data);
    }

    public static byte[] raw(StoredRecord record) {
        Object raw = record.data().get("raw");
        return raw == null ? null : Base64.getDecoder().decode(String.valueOf(raw));
    }
}
