package ai.octryx.capisco.modules.mail.providers;

import ai.octryx.capisco.moduleapi.inbound.InboundAdapter;
import ai.octryx.capisco.moduleapi.inbound.InboundAdapterProvider;
import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.imap.ImapAdapter;

import java.util.List;

/** Contributes the inbound adapter {@code imap}. */
public final class MailAdapterProvider implements InboundAdapterProvider {

    @Override
    public List<InboundAdapter> adapters(MessagingHost host) {
        return List.of(new ImapAdapter(MailModule.of(host)));
    }
}
