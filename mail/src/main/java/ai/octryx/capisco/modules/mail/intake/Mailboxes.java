package ai.octryx.capisco.modules.mail.intake;

import ai.octryx.capisco.moduleapi.inbound.AccountSummary;
import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.modules.mail.store.MailCollections;
import ai.octryx.capisco.modules.mail.store.Values;
import ai.octryx.capisco.modules.mail.thread.MailboxPolicy;

import java.util.*;

/**
 * The mailboxes the module serves: their scope comes from the host's account list, their policy is remembered each
 * time a mailbox is opened, so review and quarantine decisions work with the same rules as the poll.
 */
public final class Mailboxes {

    public static final String ADAPTER = "imap";

    private final MessagingHost host;

    public Mailboxes(MessagingHost host) {
        this.host = host;
    }

    /** Keeps the mailbox's policy for decisions taken outside a poll. */
    public void remember(Mailbox mailbox) {
        MailboxPolicy p = mailbox.policy();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("allowNew", p.allowNew());
        data.put("delegatedDomains", p.delegatedDomains());
        if (p.defaultTarget() != null) data.put("defaultTarget", p.defaultTarget());
        if (p.trustedAuthServer() != null) data.put("trustedAuthServer", p.trustedAuthServer());
        host.records().put(MailCollections.MAILBOXES, String.valueOf(mailbox.accountId()), mailbox.tenantId(), "KNOWN",
                data);
    }

    /** The mailbox with its current scope and its last remembered policy; empty when the account is gone. */
    public Optional<Mailbox> find(long accountId) {
        Optional<AccountSummary> account = account(accountId);
        if (account.isEmpty()) return Optional.empty();
        Map<String, Object> d = host.records().find(MailCollections.MAILBOXES, String.valueOf(accountId))
                .map(StoredRecord::data).orElse(Map.of());
        MailboxPolicy policy = new MailboxPolicy(accountId, Values.flag(d, "allowNew", true),
                Values.strings(d, "delegatedDomains"), Values.optionalLong(d, "defaultTarget"),
                Values.text(d, "trustedAuthServer"));
        return Optional.of(new Mailbox(accountId, account.get().tenantId(), account.get().workspaceId(), policy));
    }

    public Optional<AccountSummary> account(long accountId) {
        return accounts().stream().filter(a -> a.id() == accountId).findFirst();
    }

    /** The mailbox's name for texts people read, or "mailbox N" when it is gone. */
    public String name(long accountId) {
        return account(accountId).map(AccountSummary::name).orElse("mailbox " + accountId);
    }

    public List<AccountSummary> accounts() {
        return host.inboundAccounts(ADAPTER);
    }

    /** Whether mail of {@code mailbox} may be placed with {@code target}'s scope: it exists and shares the tenant. */
    public Optional<String> refusal(Mailbox mailbox, long target) {
        if (target == mailbox.accountId()) return Optional.empty();
        Optional<AccountSummary> found = account(target);
        if (found.isEmpty()) return Optional.of("the target mailbox " + target + " does not exist");
        if (!Objects.equals(found.get().tenantId(), mailbox.tenantId())) {
            return Optional.of("the target mailbox " + target + " belongs to another tenant");
        }
        return Optional.empty();
    }
}
