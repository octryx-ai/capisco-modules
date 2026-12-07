package ai.octryx.capisco.modules.mail;

import ai.octryx.capisco.moduleapi.messaging.MessagingHost;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Installation settings of the mail module, read below {@code app.messaging.mail.} (variables
 * {@code APP_MESSAGING_MAIL_...}); limits protect the parser, and only listed plain hosts may go without TLS.
 */
public record MailSettings(long maxMessageBytes, int maxParts, int maxDepth, int maxTextChars, int batchSize,
                           int timeoutSeconds, List<String> plainHosts, String messageIdDomain,
                           int automaticPerRecipientHour, String trustStore, String trustStorePassword,
                           String oauthRedirectUri, int diagnosticsDays, MailProtection protection) {

    public MailSettings {
        protection = protection == null ? MailProtection.defaults() : protection;
    }

    /** Settings with the default protection limits. */
    public MailSettings(long maxMessageBytes, int maxParts, int maxDepth, int maxTextChars, int batchSize,
                        int timeoutSeconds, List<String> plainHosts, String messageIdDomain,
                        int automaticPerRecipientHour, String trustStore, String trustStorePassword,
                        String oauthRedirectUri, int diagnosticsDays) {
        this(maxMessageBytes, maxParts, maxDepth, maxTextChars, batchSize, timeoutSeconds, plainHosts, messageIdDomain,
                automaticPerRecipientHour, trustStore, trustStorePassword, oauthRedirectUri, diagnosticsDays, null);
    }

    public static MailSettings from(MessagingHost host) {
        return new MailSettings(
                number(host, "mail.max-message-bytes", 25L * 1024 * 1024),
                (int) number(host, "mail.max-parts", 100),
                (int) number(host, "mail.max-depth", 8),
                (int) number(host, "mail.max-text-chars", 400_000),
                (int) number(host, "mail.batch-size", 50),
                (int) number(host, "mail.timeout-seconds", 30),
                list(host.setting("mail.plain-hosts").orElse("")),
                host.setting("mail.message-id-domain").orElse(null),
                (int) number(host, "mail.automatic-per-recipient-hour", 3),
                host.setting("mail.trust-store").orElse(null),
                host.setting("mail.trust-store-password").orElse(null),
                host.setting("mail.oauth.redirect-uri").orElse(null),
                (int) number(host, "mail.diagnostics-days", 30), MailProtection.from(host));
    }

    /** Defaults, for tests and a host without settings. */
    public static MailSettings defaults() {
        return new MailSettings(25L * 1024 * 1024, 100, 8, 400_000, 50, 30, List.of(), null, 3, null, null, null, 30,
                MailProtection.defaults());
    }

    /** Whether the operator listed this host for connections without TLS (a local test server). */
    public boolean plainAllowed(String host) {
        return host != null && plainHosts.contains(host.strip().toLowerCase(Locale.ROOT));
    }

    public MailSettings withPlainHosts(List<String> hosts) {
        return new MailSettings(maxMessageBytes, maxParts, maxDepth, maxTextChars, batchSize, timeoutSeconds,
                hosts.stream().map(h -> h.toLowerCase(Locale.ROOT)).toList(), messageIdDomain,
                automaticPerRecipientHour, trustStore, trustStorePassword, oauthRedirectUri, diagnosticsDays,
                protection);
    }

    public MailSettings withProtection(MailProtection limits) {
        return new MailSettings(maxMessageBytes, maxParts, maxDepth, maxTextChars, batchSize, timeoutSeconds,
                plainHosts, messageIdDomain, automaticPerRecipientHour, trustStore, trustStorePassword,
                oauthRedirectUri, diagnosticsDays, limits);
    }

    public MailSettings withTrustStore(String path, String password) {
        return new MailSettings(maxMessageBytes, maxParts, maxDepth, maxTextChars, batchSize, timeoutSeconds,
                plainHosts, messageIdDomain, automaticPerRecipientHour, path, password, oauthRedirectUri,
                diagnosticsDays, protection);
    }

    private static long number(MessagingHost host, String name, long fallback) {
        try {
            return host.setting(name).map(String::strip).map(Long::parseLong).filter(v -> v > 0).orElse(fallback);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static List<String> list(String value) {
        return Arrays.stream(value.split(",")).map(String::strip).filter(v -> !v.isEmpty())
                .map(v -> v.toLowerCase(Locale.ROOT)).toList();
    }
}
