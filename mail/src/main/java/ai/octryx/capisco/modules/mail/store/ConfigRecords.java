package ai.octryx.capisco.modules.mail.store;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;

import java.security.SecureRandom;
import java.util.*;

/**
 * Configuration records of one collection: form values as strings, plus state fields whose names start with an
 * underscore (e.g. sealed tokens) that never reach a form.
 */
public final class ConfigRecords {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789";

    private final ModuleRecords records;
    private final String collection;
    private final String prefix;

    public ConfigRecords(ModuleRecords records, String collection, String prefix) {
        this.records = records;
        this.collection = collection;
        this.prefix = prefix;
    }

    public List<StoredRecord> all() {
        return records.list(collection, null, 500);
    }

    public Optional<StoredRecord> find(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return records.find(collection, id.strip());
    }

    public StoredRecord require(String id) {
        return find(id).orElseThrow(() -> new NoSuchElementException("Unknown record " + id));
    }

    /** Stores form values; existing state fields of the record are kept. Returns the id. */
    public String save(String id, Map<String, String> values, Long tenantId) {
        String key = id == null || id.isBlank() ? freshId() : id.strip();
        Map<String, Object> data = new LinkedHashMap<>();
        find(key).ifPresent(old -> old.data().forEach((k, v) -> {
            if (k.startsWith("_")) data.put(k, v);
        }));
        data.putAll(values);
        records.put(collection, key, tenantId, "ACTIVE", data);
        return key;
    }

    /** Replaces the state fields of a record and keeps its form values. */
    public void saveState(String id, Map<String, Object> state) {
        StoredRecord old = require(id);
        Map<String, Object> data = new LinkedHashMap<>();
        old.data().forEach((k, v) -> {
            if (!k.startsWith("_")) data.put(k, v);
        });
        state.forEach((k, v) -> {
            if (k.startsWith("_") && v != null) data.put(k, v);
        });
        records.put(collection, id, old.tenantId(), old.state(), data);
    }

    public void delete(String id) {
        records.delete(collection, id);
    }

    /** The form values of a record: every field without a leading underscore, as text. */
    public static Map<String, String> values(StoredRecord record) {
        Map<String, String> out = new LinkedHashMap<>();
        record.data().forEach((k, v) -> {
            if (!k.startsWith("_") && v != null) out.put(k, String.valueOf(v));
        });
        return out;
    }

    private String freshId() {
        StringBuilder out = new StringBuilder(prefix).append('-');
        for (int i = 0; i < 8; i++) out.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return out.toString();
    }
}
