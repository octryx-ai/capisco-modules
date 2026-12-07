package ai.octryx.capisco.modules.mail.send;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.moduleapi.messaging.UserInfo;
import ai.octryx.capisco.modules.mail.config.MailIdentity;
import ai.octryx.capisco.modules.mail.store.ConfigRecords;
import ai.octryx.capisco.modules.mail.store.MailCollections;
import ai.octryx.capisco.modules.mail.support.TestHost;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SignatureResolverTest {

    final TestHost host = new TestHost();
    final ConfigRecords rules = new ConfigRecords(host.records, MailCollections.SIGNATURES, "sig");
    final ConfigRecords personal = new ConfigRecords(host.records, MailCollections.PERSONAL_SIGNATURES, "own");
    final SignatureResolver resolver = new SignatureResolver(host, rules, personal);
    final MailIdentity identity = MailIdentity.from(new StoredRecord("x", "id-1", null, null, Map.of("name", "Support",
            "workspaceId", "5", "fromAddress", "support@team.test", "fromName", "Support team", "profile", "p"), 0, null, null));

    {
        host.users.put("ann", new UserInfo("ann", "Ann Agent", "ann@team.test", List.of("Billing")));
        host.users.put("bob", new UserInfo("bob", "Bob Agent", null, List.of()));
        rules.save(null, Map.of("name", "Default", "scope", "workspace", "workspaceId", "5",
                "text", "{{identity.name}}"), null);
        rules.save(null, Map.of("name", "Billing", "scope", "team", "workspaceId", "5", "team", "Billing",
                "text", "{{user.name}} - Billing"), null);
    }

    @Test
    @DisplayName("Personal before team rule before workspace default; placeholders are filled")
    void order() {
        assertEquals("Ann Agent - Billing", resolver.resolve(identity, 5, "ann", "auto", "C-1").text());
        assertEquals("Support team", resolver.resolve(identity, 5, "bob", "auto", "C-1").text());
        personal.save("ann", Map.of("text", "Cheers, {{user.name}} ({{user.email}})"), null);
        var own = resolver.resolve(identity, 5, "ann", "auto", "C-1");
        assertEquals("personal", own.source());
        assertEquals("Cheers, Ann Agent (ann@team.test)", own.text());
        assertEquals("", resolver.resolve(identity, 5, "ann", "none", "C-1").text());
        assertEquals("", resolver.resolve(identity, 6, "bob", "auto", "C-1").text(), "nothing configured in workspace 6");
    }

    @Test
    @DisplayName("A locked workspace ignores personal signatures; missing placeholder values are reported")
    void lockAndMissing() {
        personal.save("bob", Map.of("text", "Bob {{user.email}}"), null);
        assertEquals(List.of("user.email"), resolver.resolve(identity, 5, "bob", "auto", "C-1").missing());
        String id = rules.all().stream().filter(r -> "workspace".equals(r.data().get("scope"))).findFirst().orElseThrow().key();
        rules.save(id, Map.of("name", "Default", "scope", "workspace", "workspaceId", "5", "text", "{{identity.name}}",
                "lockPersonal", "true"), null);
        assertTrue(resolver.lockedIn(5));
        assertEquals("workspace default", resolver.resolve(identity, 5, "bob", "auto", "C-1").source());
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(identity, 6, "bob", id, "C-1"),
                "a rule of another workspace cannot be chosen");
    }
}
