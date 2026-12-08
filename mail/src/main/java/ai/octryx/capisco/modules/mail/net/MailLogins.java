package ai.octryx.capisco.modules.mail.net;

import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.modules.mail.config.ServerAddress;
import ai.octryx.capisco.modules.mail.oauth.OAuthTokens;

/**
 * The secret a mail server login uses: a password from its variable reference, resolved on every use, or an OAuth
 * access token for XOAUTH2. A reference without a value stops the login instead of sending an empty secret.
 */
public final class MailLogins {

    private final MessagingHost host;
    private final OAuthTokens tokens;

    public MailLogins(MessagingHost host, OAuthTokens tokens) {
        this.host = host;
        this.tokens = tokens;
    }

    /** The secret for the server's login; null when it logs in without one. */
    public String secret(ServerAddress server) {
        if (server.noLogin()) return null;
        if (server.oauth()) {
            if (server.oauthConnection() == null) throw new IllegalStateException("No OAuth connection chosen");
            return tokens.accessToken(server.oauthConnection());
        }
        if (server.passwordReference() == null) throw new IllegalStateException("No password variable set");
        String value = server.passwordResolved() ? server.passwordReference()
                : host.resolveVariables(server.passwordReference());
        if (value == null || value.isEmpty() || value.contains("${")) {
            throw new IllegalStateException("The password variable " + server.passwordReference() + " has no value");
        }
        return value;
    }

    /** The approved addresses for a server, or a refusal of the egress policy. */
    public java.util.List<java.net.InetAddress> approve(ServerAddress server) {
        if (server.host() == null || server.host().isBlank()) throw new IllegalArgumentException("A host is required");
        return host.network().approve(server.host().strip(), server.port());
    }
}
