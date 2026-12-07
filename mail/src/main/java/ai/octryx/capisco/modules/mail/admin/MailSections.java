package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.admin.AdminSection;
import ai.octryx.capisco.modules.mail.MailModule;

import java.util.List;

/** The mail screens in the order the settings page shows them. */
public final class MailSections {

    private MailSections() {
    }

    public static List<AdminSection> of(MailModule module) {
        return List.of(new SmtpProfilesSection(module), new IdentitiesSection(module), new SignaturesSection(module),
                new LayoutsSection(module),
                new OAuthConnectionsSection(module), new RoutingRulesSection(module), new ReviewSection(module),
                new QuarantineSection(module), new DiagnosticsSection(module),
                new PersonalSignatureSection(module));
    }
}
