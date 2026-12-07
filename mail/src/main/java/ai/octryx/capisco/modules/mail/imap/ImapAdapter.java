package ai.octryx.capisco.modules.mail.imap;

import ai.octryx.capisco.moduleapi.inbound.AdapterAccount;
import ai.octryx.capisco.moduleapi.inbound.ConnectionCheck;
import ai.octryx.capisco.moduleapi.inbound.InboundAdapter;
import ai.octryx.capisco.moduleapi.inbound.InboundSession;
import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.admin.DisplayNames;
import ai.octryx.capisco.modules.mail.store.Diagnostics;
import jakarta.mail.Folder;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;

import java.time.Duration;
import java.util.List;

/**
 * Inbound adapter {@code imap}: one account reads one folder of a mailbox over TLS or STARTTLS, with a password or
 * XOAUTH2. The host holds the lease per account (so per mailbox folder), polls and backs off; there is no POP3.
 */
public final class ImapAdapter implements InboundAdapter {

    private final MailModule module;

    public ImapAdapter(MailModule module) {
        this.module = module;
    }

    @Override public String type() { return "imap"; }

    @Override public String label() { return "mail.imap.label"; }

    @Override public List<SettingField> settings() { return ImapAccount.fields(DisplayNames.options(module.oauthConnections())); }

    @Override
    public Duration pollInterval(AdapterAccount account) {
        return ImapAccount.of(account).pollInterval();
    }

    @Override
    public ConnectionCheck test(AdapterAccount account) {
        ImapAccount imap = ImapAccount.of(account);
        try (Store store = module.imap().connect(imap.server())) {
            List<String> folders = ImapConnector.folders(store);
            Folder folder = store.getFolder(imap.folder());
            if (!folder.exists()) {
                return new ConnectionCheck(false, "Connected, but the folder " + imap.folder() + " does not exist", folders);
            }
            folder.open(Folder.READ_ONLY);
            long validity = ((UIDFolder) folder).getUIDValidity();
            int count = folder.getMessageCount();
            folder.close(false);
            module.diagnostics().record(Diagnostics.Kind.POLL, account.id(), null, imap.folder(), "test ok", null);
            return new ConnectionCheck(true, "Connected; " + imap.folder() + " holds " + count
                    + " messages (UIDVALIDITY " + validity + ")", folders);
        } catch (Exception e) {
            module.diagnostics().record(Diagnostics.Kind.POLL, account.id(), null, imap.folder(), "test failed",
                    e.getMessage());
            return new ConnectionCheck(false, String.valueOf(e.getMessage()), List.of());
        }
    }

    @Override
    public InboundSession open(AdapterAccount account) throws Exception {
        ImapAccount imap = ImapAccount.of(account);
        return new ImapSession(module, account, imap, module.imap().connect(imap.server()));
    }
}
