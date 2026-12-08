package ai.octryx.capisco.modules.mail.net;

import ai.octryx.capisco.modules.mail.MailSettings;
import ai.octryx.capisco.modules.mail.config.ServerAddress;
import jakarta.mail.Session;

import javax.net.ssl.SSLSocketFactory;
import java.net.InetAddress;
import java.util.List;
import java.util.Properties;

/**
 * Jakarta Mail sessions for one server: sockets only to approved addresses, TLS or STARTTLS with certificate and
 * host name checks (by the TLS factory itself; the library's own check would replace it), timeouts, and XOAUTH2
 * when the login is an OAuth token. Plain text only for listed hosts.
 */
public final class MailSessions {

    private MailSessions() {
    }

    public static Session session(String protocol, ServerAddress server, List<InetAddress> approved,
                                  MailSettings settings) {
        if (server.host() == null || server.host().isBlank()) throw new IllegalArgumentException("A host is required");
        if (server.plain() && !settings.plainAllowed(server.host())) {
            throw new SecurityException("Connections without TLS are allowed only for hosts in app.messaging.mail.plain-hosts");
        }
        String p = "mail." + protocol;
        Properties props = new Properties();
        long timeout = settings.timeoutSeconds() * 1000L;
        props.put(p + ".host", server.host());
        props.put(p + ".port", String.valueOf(server.port()));
        props.put(p + ".connectiontimeout", String.valueOf(timeout));
        props.put(p + ".timeout", String.valueOf(timeout));
        props.put(p + ".writetimeout", String.valueOf(timeout));
        // Without this, a failed TLS connection is retried with the library's default sockets: unpinned, default trust.
        props.put(p + ".socketFactory.fallback", "false");
        SSLSocketFactory trust = MailTls.factory(settings.trustStore(), settings.trustStorePassword());
        PinnedTlsSocketFactory tls = new PinnedTlsSocketFactory(approved, trust);
        if (server.tls()) {
            props.put(p + ".ssl.enable", "true");
            props.put(p + ".ssl.socketFactory", tls);
            props.put(p + ".ssl.checkserveridentity", "false");
        } else {
            props.put(p + ".socketFactory", new PinnedSocketFactory(approved));
            if (!server.plain()) {
                props.put(p + ".starttls.enable", "true");
                props.put(p + ".starttls.required", "true");
                props.put(p + ".ssl.socketFactory", tls);
                props.put(p + ".ssl.checkserveridentity", "false");
            }
        }
        if (protocol.equals("smtp")) {
            props.put("mail.smtp.auth", String.valueOf(!server.noLogin()));
            props.put("mail.smtp.sendpartial", "true");
        }
        if (server.oauth()) {
            props.put(p + ".auth.mechanisms", "XOAUTH2");
            props.put(p + ".auth.login.disable", "true");
            props.put(p + ".auth.plain.disable", "true");
        }
        return Session.getInstance(props);
    }
}
