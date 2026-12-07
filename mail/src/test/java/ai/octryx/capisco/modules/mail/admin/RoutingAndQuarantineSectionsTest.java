package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.admin.AdminCaller;
import ai.octryx.capisco.moduleapi.inbound.AccountSummary;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.MailSettings;
import ai.octryx.capisco.modules.mail.support.TestHost;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RoutingAndQuarantineSectionsTest {

    final TestHost host = new TestHost();
    final MailModule module;
    final AdminCaller admin = new AdminCaller("admin", true, "test");

    RoutingAndQuarantineSectionsTest() {
        host.accounts.add(new AccountSummary(1, "Support", 7L, 1L, true));
        host.accounts.add(new AccountSummary(2, "Billing", 7L, 1L, true));
        module = new MailModule(host, MailSettings.defaults(), Clock.systemUTC());
    }

    @Test
    @DisplayName("Rules are versioned on save, shown in words, and 'Try rules' explains each rule's verdict")
    void routingRules() {
        var section = new RoutingRulesSection(module);
        assertTrue(section.fields().stream().anyMatch(f -> f.name().equals("target") && f.options().contains("2|Billing")));
        String id = section.save(admin, null, Map.of("name", "Billing", "priority", "10", "aliases", "billing@team.test",
                "action", "place", "target", "2"));
        section.save(admin, id, Map.of("name", "Billing", "priority", "10", "aliases", "billing@team.test, @pay.test",
                "action", "place", "target", "2"));
        assertEquals("2", module.routingRules().require(id).text("_version"));
        var row = section.rows(admin).getFirst();
        assertEquals("new conversation in Billing", row.cells().get("then"));
        assertFalse(row.values().containsKey("_version"), "state never reaches the form");

        var tried = section.run(admin, "try", null, Map.of("mailbox", "1", "sender", "ann@example.test",
                "to", "x@pay.test", "class", "personal"));
        assertTrue(tried.ok(), tried.message());
        assertTrue(tried.message().startsWith("new conversation in Billing by rule 'Billing'"), tried.message());
        assertTrue(tried.details().getFirst().contains("matches - alias x@pay.test"), tried.details().toString());

        assertThrows(IllegalArgumentException.class, () -> section.save(admin, null, Map.of("name", "Bad",
                "action", "ignore", "target", "2")), "only placing rules have a target");
        assertThrows(IllegalArgumentException.class, () -> section.save(admin, null, Map.of("name", "Bad",
                "target", "99")), "unknown target");
    }

    @Test
    @DisplayName("Quarantine rows offer only the release modes their reason allows")
    void quarantineRows() {
        var mailbox = module.mailboxes().find(1).orElseThrow();
        module.quarantine().hold(mailbox, "k1", ai.octryx.capisco.modules.mail.quarantine.Quarantine.Reason.SUSPICIOUS,
                "a program", "ann@example.test", "Invoice", 2048);
        module.quarantine().hold(mailbox, "k2", ai.octryx.capisco.modules.mail.quarantine.Quarantine.Reason.OVERSIZED,
                "too large", null, null, 90_000_000);
        var rows = new QuarantineSection(module).rows(admin);
        assertEquals(2, rows.size());
        var byId = rows.stream().collect(java.util.stream.Collectors.toMap(r -> r.id(), r -> r.actions()));
        assertEquals(java.util.List.of("release", "discard"), byId.get("k1"));
        var section = new QuarantineSection(module);
        var refused = section.run(admin, "release", "k2", Map.of("mode", "as-is"));
        assertFalse(refused.ok(), "a mail too large to read is only released as plain text");
        assertTrue(refused.message().contains("plain text"), refused.message());
        assertEquals("Support", rows.getFirst().cells().get("mailbox"));
    }
}
