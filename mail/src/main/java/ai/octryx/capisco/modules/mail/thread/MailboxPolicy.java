package ai.octryx.capisco.modules.mail.thread;

import java.util.List;
import java.util.Locale;

/**
 * What one mailbox accepts: whether unknown mail starts new conversations, the delegated answer rule (sender domains
 * that may answer without being a participant), the account new mail goes to when no routing rule applies, and the
 * authentication server whose results the mailbox trusts.
 */
public record MailboxPolicy(long accountId, boolean allowNew, List<String> delegatedDomains, Long defaultTarget,
                            String trustedAuthServer) {

    public MailboxPolicy {
        delegatedDomains = delegatedDomains == null ? List.of() : List.copyOf(delegatedDomains);
        trustedAuthServer = trustedAuthServer == null || trustedAuthServer.isBlank() ? null
                : trustedAuthServer.strip().toLowerCase(Locale.ROOT);
    }

    public MailboxPolicy(long accountId, boolean allowNew, List<String> delegatedDomains) {
        this(accountId, allowNew, delegatedDomains, null, null);
    }

    public boolean delegated(String address) {
        if (address == null) return false;
        int at = address.lastIndexOf('@');
        return at > 0 && delegatedDomains.contains(address.substring(at + 1).toLowerCase(Locale.ROOT));
    }

    /** The account unmatched mail goes to without a routing rule: the default target, else this mailbox. */
    public long fallbackTarget() {
        return defaultTarget == null ? accountId : defaultTarget;
    }
}
