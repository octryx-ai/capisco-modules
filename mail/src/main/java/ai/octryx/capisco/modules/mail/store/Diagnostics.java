package ai.octryx.capisco.modules.mail.store;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Technical history for administrators: polls, parsing, thread decisions, delivery reports and send attempts.
 * Never holds message bodies or secrets; old entries are purged after the configured number of days.
 */
public final class Diagnostics {

    /** What a diagnostic line is about. */
    public enum Kind { POLL, PARSE, THREAD, ROUTE, REPORT, LOOP, QUARANTINE, SEND, OAUTH }

    private static final int MAX_DETAIL = 1000;

    private final ModuleRecords records;
    private final Clock clock;
    private final int keepDays;
    private final AtomicInteger writes = new AtomicInteger();

    public Diagnostics(ModuleRecords records, Clock clock, int keepDays) {
        this.records = records;
        this.clock = clock;
        this.keepDays = keepDays;
    }

    public void record(Kind kind, Long accountId, String subject, String reference, String outcome, String detail) {
        Instant now = clock.instant();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("at", now.toString());
        data.put("kind", kind.name());
        if (accountId != null) data.put("account", accountId);
        if (subject != null) data.put("subject", clip(subject, 200));
        if (reference != null) data.put("reference", clip(reference, 300));
        data.put("outcome", outcome);
        if (detail != null) data.put("detail", clip(detail, MAX_DETAIL));
        records.put(MailCollections.DIAGNOSTICS, now.toEpochMilli() + "-" + UUID.randomUUID(), null, kind.name(), data);
        if (writes.incrementAndGet() % 200 == 1) {
            records.purge(MailCollections.DIAGNOSTICS, now.minus(Duration.ofDays(keepDays)));
        }
    }

    public List<StoredRecord> latest(int limit) {
        return records.latest(MailCollections.DIAGNOSTICS, limit);
    }

    static String clip(String text, int max) {
        String clean = text.replaceAll("[\\r\\n\\t]+", " ").strip();
        return clean.length() > max ? clean.substring(0, max) : clean;
    }
}
