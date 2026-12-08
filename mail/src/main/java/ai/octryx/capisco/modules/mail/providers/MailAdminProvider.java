package ai.octryx.capisco.modules.mail.providers;

import ai.octryx.capisco.moduleapi.admin.AdminSection;
import ai.octryx.capisco.moduleapi.admin.AdminSectionProvider;
import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.admin.MailSections;

import java.util.List;

/** Contributes the mail screens: profiles, identities, signatures, OAuth, review and diagnostics. */
public final class MailAdminProvider implements AdminSectionProvider {

    @Override
    public List<AdminSection> sections(MessagingHost host) {
        return MailSections.of(MailModule.of(host));
    }
}
