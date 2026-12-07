package ai.octryx.capisco.modules.mail.config;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.modules.mail.store.Values;

/**
 * How mail leaves: an SMTP server with TLS mode and login, or the local test transport that keeps messages in the
 * module instead of delivering them. The password is a variable reference, never a value.
 */
public record SmtpProfile(String id, String name, String transport, String host, int port, String security,
                          String username, String auth, String passwordReference, String oauthConnection,
                          int timeoutSeconds) {

    public static final String SMTP = "smtp";
    public static final String TEST = "test";

    public static SmtpProfile from(StoredRecord record) {
        var v = record.data();
        String security = Values.text(v, "security", "starttls");
        return new SmtpProfile(record.key(), Values.text(v, "name", record.key()), Values.text(v, "transport", SMTP),
                Values.text(v, "host"), Values.number(v, "port", "tls".equals(security) ? 465 : 587), security,
                Values.text(v, "username"), Values.text(v, "auth", "password"), Values.text(v, "password"),
                Values.text(v, "oauthConnection"), Values.number(v, "timeoutSeconds", 30));
    }

    public boolean testTransport() {
        return TEST.equals(transport);
    }

    public ServerAddress server() {
        return new ServerAddress(host, port, security, username, auth, passwordReference, false, oauthConnection);
    }
}
