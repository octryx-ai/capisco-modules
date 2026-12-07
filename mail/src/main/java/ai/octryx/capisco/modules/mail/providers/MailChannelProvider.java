package ai.octryx.capisco.modules.mail.providers;

import ai.octryx.capisco.moduleapi.channel.MessageChannel;
import ai.octryx.capisco.moduleapi.channel.MessageChannelProvider;
import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.send.MailChannel;

import java.util.List;

/** Contributes the outbox channel {@code mail}. */
public final class MailChannelProvider implements MessageChannelProvider {

    @Override
    public List<MessageChannel> channels(MessagingHost host) {
        return List.of(new MailChannel(MailModule.of(host)));
    }
}
