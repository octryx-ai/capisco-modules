package ai.octryx.capisco.modules.mail.support;

import ai.octryx.capisco.moduleapi.messaging.*;

import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * A messaging host for module tests: records in memory, a reversible seal that marks sealed text, an egress policy
 * that only lets loopback through, variables and users from maps, and triggers counted per idempotency key.
 */
public class TestHost implements MessagingHost {

    public final MemoryRecords records = new MemoryRecords();
    public final Map<String, String> variables = new HashMap<>();
    public final Map<String, UserInfo> users = new HashMap<>();
    public final Map<String, String> settings = new HashMap<>();
    public final Map<String, Map<String, Object>> fired = new LinkedHashMap<>();
    public final List<String> approvedHosts = new ArrayList<>();
    public final List<ai.octryx.capisco.moduleapi.inbound.AccountSummary> accounts = new ArrayList<>();
    public ConversationGateway conversations;

    @Override
    public ConversationGateway conversations() {
        return conversations;
    }

    @Override
    public OutboxGateway outbox() {
        throw new UnsupportedOperationException();
    }

    @Override
    public TriggerGateway triggers() {
        return (type, account, payload, key) -> {
            if (fired.containsKey(key)) return 0;
            fired.put(key, payload);
            return 1;
        };
    }

    @Override
    public Optional<String> setting(String name) {
        return Optional.ofNullable(settings.get(name));
    }

    @Override
    public ModuleRecords records() {
        return records;
    }

    @Override
    public SecretSeal secrets() {
        return new SecretSeal() {
            @Override
            public String seal(String plain) {
                return "sealed:" + Base64.getEncoder().encodeToString(new StringBuilder(plain).reverse().toString()
                        .getBytes(StandardCharsets.UTF_8));
            }

            @Override
            public Optional<String> open(String sealed) {
                if (!sealed.startsWith("sealed:")) return Optional.empty();
                return Optional.of(new StringBuilder(new String(Base64.getDecoder().decode(sealed.substring(7)),
                        StandardCharsets.UTF_8)).reverse().toString());
            }
        };
    }

    @Override
    public NetworkAccess network() {
        return new NetworkAccess() {
            @Override
            public List<InetAddress> approve(String host, int port) {
                approvedHosts.add(host + ":" + port);
                if (!host.equals("127.0.0.1") && !host.equals("localhost")) {
                    throw new SecurityException("The target is not allowed by the installation policy");
                }
                return List.of(InetAddress.getLoopbackAddress());
            }

            @Override
            public void approveUrl(String url) {
                approve(URI.create(url).getHost(), 443);
            }
        };
    }

    @Override
    public String resolveVariables(String text) {
        String out = text;
        for (var e : variables.entrySet()) out = out.replace("${" + e.getKey() + "}", e.getValue());
        return out;
    }

    @Override
    public List<ai.octryx.capisco.moduleapi.inbound.AccountSummary> inboundAccounts(String adapterType) {
        return List.copyOf(accounts);
    }

    @Override
    public Optional<UserInfo> user(String username) {
        return Optional.ofNullable(username == null ? null : users.get(username));
    }
}
