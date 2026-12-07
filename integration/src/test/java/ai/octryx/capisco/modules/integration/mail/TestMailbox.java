package ai.octryx.capisco.modules.integration.mail;

import ai.octryx.capisco.messaging.inbound.InboundAccount;
import ai.octryx.capisco.messaging.inbound.InboundAccountRepository;
import ai.octryx.capisco.moduleapi.inbound.AdapterAccount;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * An inbound account as the host hands it to the adapter: stored in the core's account table (so the conversation
 * gateway knows its tenant and workspace), settings resolved, cursors kept across sessions like the host does.
 */
final class TestMailbox implements AdapterAccount {

    final Map<String, String> settings;
    final Map<String, String> cursors = new ConcurrentHashMap<>();
    private final InboundAccount account;

    TestMailbox(InboundAccountRepository accounts, long tenant, long workspace, Map<String, String> settings) {
        InboundAccount a = new InboundAccount();
        a.setAdapterType("imap");
        a.setName("Support inbox " + workspace);
        a.setTenantId(tenant);
        a.setWorkspaceId(workspace);
        a.setCreatedAt(Instant.now());
        this.account = accounts.save(a);
        this.settings = new ConcurrentHashMap<>(settings);
    }

    @Override public long id() { return account.getId(); }
    @Override public String name() { return account.getName(); }
    @Override public String adapterType() { return "imap"; }
    @Override public Long tenantId() { return account.getTenantId(); }
    @Override public Long workspaceId() { return account.getWorkspaceId(); }
    @Override public Optional<String> setting(String name) { return Optional.ofNullable(settings.get(name)); }
    @Override public Optional<String> cursor(String key) { return Optional.ofNullable(cursors.get(key)); }
    @Override public void saveCursor(String key, String value) { cursors.put(key, value); }
}
