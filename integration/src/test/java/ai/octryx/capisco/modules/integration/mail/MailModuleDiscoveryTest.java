package ai.octryx.capisco.modules.integration.mail;

import ai.octryx.capisco.moduleapi.admin.AdminSection;
import ai.octryx.capisco.moduleapi.workflow.WorkflowExtensionProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

/** The core's discovery finds everything the mail jar contributes, and its English seed texts ship with it. */
class MailModuleDiscoveryTest extends MailTestBase {

    @Test
    @DisplayName("Adapter imap, channel mail, the settings screens, trigger mail.received and node mail.send")
    void discovered() throws Exception {
        assertTrue(adapters.find("imap").isPresent());
        assertTrue(channels.find("mail").isPresent());
        assertEquals(List.of("mail.smtp-profiles", "mail.identities", "mail.signatures", "mail.layouts", "mail.oauth-connections",
                "mail.routing", "mail.review", "mail.quarantine", "mail.diagnostics", "mail.personal-signature"), List.copyOf(sections.all().keySet()));
        assertEquals(AdminSection.Audience.SELF, sections.all().get("mail.personal-signature").audience());
        List<String> ids = new ArrayList<>();
        for (WorkflowExtensionProvider p : ServiceLoader.load(WorkflowExtensionProvider.class)) {
            p.triggerTypes(host).forEach(t -> ids.add(t.id()));
            p.nodeTypes(host).forEach(n -> ids.add(n.id()));
        }
        assertTrue(ids.containsAll(List.of("mail.received", "mail.before-send", "mail.send")), String.valueOf(ids));
        var seed = getClass().getClassLoader().getResource("i18n/en/translation/mailModule.json");
        assertNotNull(seed, "the English seed is in the jar where the core's seed loader looks");
        String texts = new String(seed.openStream().readAllBytes());
        for (var section : sections.all().values()) {
            assertTrue(texts.contains("\"" + section.label() + "\""), "seed for " + section.label());
        }
    }
}
