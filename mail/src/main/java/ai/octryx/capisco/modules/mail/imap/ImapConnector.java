package ai.octryx.capisco.modules.mail.imap;

import ai.octryx.capisco.modules.mail.MailSettings;
import ai.octryx.capisco.modules.mail.config.ServerAddress;
import ai.octryx.capisco.modules.mail.net.MailLogins;
import ai.octryx.capisco.modules.mail.net.MailSessions;
import jakarta.mail.Folder;
import jakarta.mail.MessagingException;
import jakarta.mail.Store;

import java.util.ArrayList;
import java.util.List;

/**
 * Opens IMAP stores through the egress policy with TLS checks and the account's login. Errors name the step that
 * failed (policy, connect, login) without echoing secrets.
 */
public final class ImapConnector {

    private final MailLogins logins;
    private final MailSettings settings;

    public ImapConnector(MailLogins logins, MailSettings settings) {
        this.logins = logins;
        this.settings = settings;
    }

    public Store connect(ServerAddress server) throws MessagingException {
        var approved = logins.approve(server);
        var session = MailSessions.session("imap", server, approved, settings);
        String secret = logins.secret(server);
        Store store = session.getStore("imap");
        try {
            store.connect(server.host(), server.port(), server.username(), secret);
        } catch (jakarta.mail.AuthenticationFailedException e) {
            throw new MessagingException("The server refused the login for " + server.username());
        }
        return store;
    }

    /** All folder names of the mailbox, for the connection test and the folder choice. */
    public static List<String> folders(Store store) throws MessagingException {
        List<String> out = new ArrayList<>();
        for (Folder folder : store.getDefaultFolder().list("*")) {
            if ((folder.getType() & Folder.HOLDS_MESSAGES) != 0) out.add(folder.getFullName());
            if (out.size() >= 200) break;
        }
        return out;
    }
}
