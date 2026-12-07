package ai.octryx.capisco.modules.mail.support;

import ai.octryx.capisco.moduleapi.messaging.AppendResult;
import ai.octryx.capisco.moduleapi.messaging.ConversationGateway;
import ai.octryx.capisco.moduleapi.messaging.InboundEntry;

import java.util.*;

/** Conversations per mailbox scope in memory: entries by external id, participants and recorded events. */
public class MemoryConversations implements ConversationGateway {

    /** One stored conversation. */
    public record Conversation(long scope, String reference, List<InboundEntry> entries, Set<String> people,
                               List<String> events) {
    }

    public final Map<String, Conversation> byReference = new LinkedHashMap<>();
    private int next = 1;

    @Override
    public AppendResult appendInbound(InboundEntry entry) {
        Conversation c;
        boolean created = entry.conversationReference() == null;
        if (created) {
            String ref = "C-" + String.format("%08d", next++);
            c = new Conversation(entry.accountId(), ref, new ArrayList<>(), new LinkedHashSet<>(), new ArrayList<>());
            byReference.put(ref, c);
        } else {
            c = byReference.get(entry.conversationReference());
            if (c == null || c.scope() != entry.accountId()) throw new IllegalArgumentException("Unknown conversation");
        }
        c.entries().add(entry);
        if (entry.fromAddress() != null) c.people().add(entry.fromAddress());
        return new AppendResult(c.reference(), c.reference() + "/" + c.entries().size(), created, false);
    }

    @Override
    public Optional<String> resolveReference(long accountId, String reference) {
        Conversation c = byReference.get(reference);
        return c != null && c.scope() == accountId ? Optional.of(reference) : Optional.empty();
    }

    @Override
    public List<PublicEntry> publicHistory(long accountId, String reference) {
        return List.of();
    }

    @Override
    public List<String> locate(long accountId, String channel, String externalId) {
        return byReference.values().stream().filter(c -> c.scope() == accountId)
                .filter(c -> c.entries().stream().anyMatch(e -> externalId.equals(e.externalId())))
                .map(Conversation::reference).toList();
    }

    @Override
    public List<String> participants(long accountId, String reference) {
        return resolveReference(accountId, reference).map(r -> List.copyOf(byReference.get(r).people())).orElse(List.of());
    }

    @Override
    public void recordEvent(long accountId, String reference, String eventType, String text) {
        Conversation c = byReference.get(reference);
        if (c == null || c.scope() != accountId) throw new IllegalArgumentException("Unknown conversation");
        c.events().add(eventType + ": " + text);
    }

    public Conversation only() {
        if (byReference.size() != 1) throw new AssertionError("conversations: " + byReference.keySet());
        return byReference.values().iterator().next();
    }
}
