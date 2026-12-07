package ai.octryx.capisco.modules.mail.support;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** The host's record store in memory, with the same uniqueness and version rules. */
public final class MemoryRecords implements ModuleRecords {

    private final Map<String, StoredRecord> rows = new LinkedHashMap<>();
    private final AtomicLong tick = new AtomicLong();

    private static String id(String collection, String key) {
        return collection + "\u0000" + key;
    }

    private Instant now() {
        return Instant.ofEpochMilli(1_800_000_000_000L + tick.incrementAndGet());
    }

    @Override
    public synchronized boolean insert(String collection, String key, Long tenantId, String state, Map<String, Object> data) {
        if (rows.containsKey(id(collection, key))) return false;
        Instant at = now();
        rows.put(id(collection, key), new StoredRecord(collection, key, tenantId, state, copy(data), 1, at, at));
        return true;
    }

    @Override
    public synchronized StoredRecord put(String collection, String key, Long tenantId, String state, Map<String, Object> data) {
        StoredRecord old = rows.get(id(collection, key));
        Instant at = now();
        StoredRecord row = new StoredRecord(collection, key, tenantId, state, copy(data), old == null ? 1 : old.version() + 1,
                old == null ? at : old.createdAt(), at);
        rows.put(id(collection, key), row);
        return row;
    }

    @Override
    public synchronized boolean replace(String collection, String key, long expectedVersion, String state,
                                        Map<String, Object> data) {
        StoredRecord old = rows.get(id(collection, key));
        if (old == null || old.version() != expectedVersion) return false;
        rows.put(id(collection, key), new StoredRecord(collection, key, old.tenantId(), state, copy(data),
                old.version() + 1, old.createdAt(), now()));
        return true;
    }

    @Override
    public synchronized Optional<StoredRecord> find(String collection, String key) {
        return Optional.ofNullable(rows.get(id(collection, key)));
    }

    @Override
    public synchronized List<StoredRecord> list(String collection, String state, int limit) {
        return rows.values().stream().filter(r -> r.collection().equals(collection))
                .filter(r -> state == null || state.equals(r.state()))
                .sorted(Comparator.comparing(StoredRecord::updatedAt)).limit(limit).toList();
    }

    @Override
    public synchronized List<StoredRecord> latest(String collection, int limit) {
        return rows.values().stream().filter(r -> r.collection().equals(collection))
                .sorted(Comparator.comparing(StoredRecord::updatedAt).reversed()).limit(limit).toList();
    }

    @Override
    public synchronized boolean delete(String collection, String key) {
        return rows.remove(id(collection, key)) != null;
    }

    @Override
    public synchronized int purge(String collection, Instant before) {
        List<String> old = rows.entrySet().stream().filter(e -> e.getValue().collection().equals(collection)
                && e.getValue().updatedAt().isBefore(before)).map(Map.Entry::getKey).toList();
        old.forEach(rows::remove);
        return old.size();
    }

    /** Every stored record as text, to prove secrets never appear in the clear. */
    public synchronized String dump() {
        return rows.values().toString();
    }

    /** A JSON round trip in spirit: nested maps and lists are copied, numbers stay numbers. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> copy(Map<String, Object> data) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (data == null) return out;
        data.forEach((k, v) -> out.put(k, v instanceof Map<?, ?> m ? copy((Map<String, Object>) m)
                : v instanceof List<?> l ? List.copyOf(l) : v));
        return out;
    }
}
