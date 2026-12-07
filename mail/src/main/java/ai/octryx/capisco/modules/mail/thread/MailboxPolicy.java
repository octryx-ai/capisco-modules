package ai.octryx.capisco.modules.mail.thread;

import java.util.List;
import java.util.Locale;

/**
 * What one mailbox accepts: whether unknown mail starts new conversations, and the delegated answer rule, the
 * sender domains that may answer a conversation without being a participant.
 */
public record MailboxPolicy(long accountId, boolean allowNew, List<String> delegatedDomains) {

    public MailboxPolicy {
        delegatedDomains = delegatedDomains == null ? List.of() : List.copyOf(delegatedDomains);
    }

    public boolean delegated(String address) {
        if (address == null) return false;
        int at = address.lastIndexOf('@');
        return at > 0 && delegatedDomains.contains(address.substring(at + 1).toLowerCase(Locale.ROOT));
    }
}
