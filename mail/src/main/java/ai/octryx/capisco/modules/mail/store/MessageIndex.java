package ai.octryx.capisco.modules.mail.store;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What the module knows about message ids: received ones per account (content hash, conversation, own references)
 * and sent ones (conversation, recipients, delivery reports). Ids are kept exactly as received.
 */
public final class MessageIndex {

    private final ModuleRecords records;

    public MessageIndex(ModuleRecords records) {
        this.records = records;
    }

    public Optional<StoredRecord> received(long accountId, String messageId) {
        return records.find(MailCollections.MESSAGES, receivedKey(accountId, messageId));
    }

    public void putReceived(long accountId, Long tenantId, String messageId, Map<String, Object> data) {
        records.put(MailCollections.MESSAGES, receivedKey(accountId, messageId), tenantId, "RECEIVED", data);
    }

    /** The references a received message carried, oldest first; empty when unknown. */
    public List<String> referencesOf(long workspaceId, String messageId) {
        return records.find(MailCollections.MESSAGES, chainKey(workspaceId, messageId))
                .map(r -> Values.strings(r.data(), "references")).orElse(List.of());
    }

    /** Keeps a received message's reference chain for answers from the workspace. */
    public void putChain(long workspaceId, String messageId, List<String> references) {
        records.put(MailCollections.MESSAGES, chainKey(workspaceId, messageId), null, "CHAIN",
                Map.of("references", references));
    }

    public Optional<StoredRecord> sent(String messageId) {
        return records.find(MailCollections.SENT, key(messageId));
    }

    public void putSent(String messageId, Long tenantId, String state, Map<String, Object> data) {
        records.put(MailCollections.SENT, key(messageId), tenantId, state, data);
    }

    static String receivedKey(long accountId, String messageId) {
        return "a" + accountId + "|" + key(messageId);
    }

    static String chainKey(long workspaceId, String messageId) {
        return "w" + workspaceId + "|" + key(messageId);
    }

    /** Message ids longer than a record key are shortened with a hash, so every id has one stable key. */
    static String key(String messageId) {
        String id = messageId == null ? "" : messageId.strip();
        if (id.length() <= 300) return id;
        return id.substring(0, 200) + "#" + Hashes.sha256(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
