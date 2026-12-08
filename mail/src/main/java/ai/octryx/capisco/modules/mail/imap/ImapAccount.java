package ai.octryx.capisco.modules.mail.imap;

import ai.octryx.capisco.moduleapi.inbound.AdapterAccount;
import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.modules.mail.config.ServerAddress;
import ai.octryx.capisco.modules.mail.intake.Mailbox;
import ai.octryx.capisco.modules.mail.thread.MailboxPolicy;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The account form of the IMAP adapter and its typed reading. The password is a variable reference that the host
 * resolves on every read; an OAuth login names an OAuth connection instead.
 */
public record ImapAccount(ServerAddress server, String folder, Duration pollInterval, String afterIntake,
                          String moveTo, Mailbox mailbox) {

    public static List<SettingField> fields(List<String> oauthConnections) {
        return List.of(
                SettingField.text("host", "mail.imap.host", true),
                field("port", "mail.imap.port", SettingField.Type.NUMBER, "993", null),
                SettingField.select("security", "mail.imap.security", List.of("tls", "starttls", "none"), "tls"),
                SettingField.text("username", "mail.imap.username", true),
                SettingField.select("auth", "mail.imap.auth", List.of("password", "oauth"), "password"),
                new SettingField("password", "mail.imap.password", SettingField.Type.SECRET, false, List.of(), null,
                        "mail.imap.password.help"),
                new SettingField("oauthConnection", "mail.imap.oauthConnection", SettingField.Type.SELECT, false,
                        oauthConnections, null, null),
                field("folder", "mail.imap.folder", SettingField.Type.TEXT, "INBOX", "mail.imap.folder.help"),
                field("pollSeconds", "mail.imap.pollSeconds", SettingField.Type.NUMBER, "60", null),
                new SettingField("afterIntake", "mail.imap.afterIntake", SettingField.Type.SELECT, true,
                        List.of("keep", "seen", "move"), "keep", "mail.imap.afterIntake.help"),
                field("moveTo", "mail.imap.moveTo", SettingField.Type.TEXT, null, null),
                new SettingField("allowNew", "mail.imap.allowNew", SettingField.Type.BOOLEAN, false, List.of(), "true",
                        "mail.imap.allowNew.help"),
                field("delegatedDomains", "mail.imap.delegatedDomains", SettingField.Type.TEXT, null,
                        "mail.imap.delegatedDomains.help"),
                field("defaultTarget", "mail.imap.defaultTarget", SettingField.Type.NUMBER, null,
                        "mail.imap.defaultTarget.help"),
                field("trustedAuthServer", "mail.imap.trustedAuthServer", SettingField.Type.TEXT, null,
                        "mail.imap.trustedAuthServer.help"));
    }

    public static ImapAccount of(AdapterAccount account) {
        String security = account.setting("security").orElse("tls");
        int port = number(account.setting("port").orElse(null), "tls".equals(security) ? 993 : 143);
        ServerAddress server = new ServerAddress(account.setting("host").orElse(null), port, security,
                account.setting("username").orElse(null), account.setting("auth").orElse("password"),
                account.setting("password").orElse(null), true, account.setting("oauthConnection").orElse(null));
        long seconds = Math.max(10, number(account.setting("pollSeconds").orElse(null), 60));
        List<String> delegated = Arrays.stream(account.setting("delegatedDomains").orElse("").split("[,;\\s]+"))
                .map(String::strip).filter(s -> !s.isEmpty()).map(s -> s.toLowerCase(Locale.ROOT)).toList();
        boolean allowNew = !"false".equalsIgnoreCase(account.setting("allowNew").orElse("true"));
        Mailbox mailbox = new Mailbox(account.id(), account.tenantId(), account.workspaceId(),
                new MailboxPolicy(account.id(), allowNew, delegated, target(account.setting("defaultTarget").orElse(null)),
                        account.setting("trustedAuthServer").orElse(null)));
        return new ImapAccount(server, account.setting("folder").orElse("INBOX"), Duration.ofSeconds(seconds),
                account.setting("afterIntake").orElse("keep"), account.setting("moveTo").orElse(null), mailbox);
    }

    private static SettingField field(String name, String label, SettingField.Type type, String fallback, String help) {
        return new SettingField(name, label, type, false, List.of(), fallback, help);
    }

    private static Long target(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Long.parseLong(value.strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int number(String value, int fallback) {
        try {
            return value == null ? fallback : Integer.parseInt(value.strip());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
