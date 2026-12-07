package ai.octryx.capisco.modules.mail.oauth;

import ai.octryx.capisco.modules.mail.config.OAuthConnection;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * The authorisation server of a connection. Microsoft 365 and Google have fixed endpoints and mail scopes; a
 * custom connection names its own (any provider with XOAUTH2, or a test server).
 */
public record OAuthEndpoints(String authorizeUrl, String tokenUrl, String revokeUrl, String scopes,
                             boolean offlinePrompt) {

    static final String MICROSOFT_SCOPES = "offline_access https://outlook.office.com/IMAP.AccessAsUser.All "
            + "https://outlook.office.com/SMTP.Send";
    static final String GOOGLE_SCOPES = "https://mail.google.com/";

    public static OAuthEndpoints of(OAuthConnection c) {
        return switch (c.provider()) {
            case "microsoft" -> {
                String tenant = URLEncoder.encode(c.tenant() == null ? "organizations" : c.tenant(), StandardCharsets.UTF_8);
                String base = "https://login.microsoftonline.com/" + tenant + "/oauth2/v2.0/";
                yield new OAuthEndpoints(base + "authorize", base + "token", null, MICROSOFT_SCOPES, false);
            }
            case "google" -> new OAuthEndpoints("https://accounts.google.com/o/oauth2/v2/auth",
                    "https://oauth2.googleapis.com/token", "https://oauth2.googleapis.com/revoke", GOOGLE_SCOPES, true);
            default -> new OAuthEndpoints(required(c.authorizeUrl(), "authorisation URL"), required(c.tokenUrl(), "token URL"),
                    c.revokeUrl(), c.scopes() == null ? "" : c.scopes(), false);
        };
    }

    private static String required(String value, String what) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("A custom connection needs its " + what);
        return value;
    }
}
