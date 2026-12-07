package ai.octryx.capisco.modules.mail.config;

/**
 * Where and how to log in to a mail server: TLS mode {@code tls}, {@code starttls} or {@code none}, and the login
 * by {@code password}, {@code oauth} (XOAUTH2 with a connection) or {@code none}. The password is a variable
 * reference, or already resolved when the host handed it over that way.
 */
public record ServerAddress(String host, int port, String security, String username, String auth,
                            String passwordReference, boolean passwordResolved, String oauthConnection) {

    public boolean tls() {
        return "tls".equals(security);
    }

    public boolean startTls() {
        return "starttls".equals(security);
    }

    public boolean plain() {
        return "none".equals(security);
    }

    public boolean oauth() {
        return "oauth".equals(auth);
    }

    public boolean noLogin() {
        return "none".equals(auth);
    }
}
