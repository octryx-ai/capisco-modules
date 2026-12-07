package ai.octryx.capisco.modules.mail;

import ai.octryx.capisco.moduleapi.messaging.MessagingHost;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Limits against floods and loops and the quarantine's file rules, read below {@code app.messaging.mail.}: personal
 * mails per sender and hour that may start workflows, the cool-down after a limit tripped, automatic mails per
 * identity and hour, relays a mail may have passed, and file types that are held.
 */
public record MailProtection(int senderPerHour, int cooldownMinutes, int identityPerHour, int maxHops,
                             List<String> heldExtensions) {

    public static final List<String> HELD_EXTENSIONS = List.of("exe", "com", "scr", "pif", "bat", "cmd", "msi", "msp",
            "vbs", "vbe", "js", "jse", "wsf", "wsh", "hta", "cpl", "lnk", "ps1", "psm1", "jar", "dll", "reg", "iso",
            "img", "docm", "xlsm", "pptm", "appx", "msix");

    public MailProtection {
        heldExtensions = heldExtensions.stream().map(e -> e.strip().toLowerCase(Locale.ROOT).replaceFirst("^\\.", ""))
                .filter(e -> !e.isEmpty()).distinct().toList();
    }

    public static MailProtection defaults() {
        return new MailProtection(20, 60, 100, 30, HELD_EXTENSIONS);
    }

    public static MailProtection from(MessagingHost host) {
        MailProtection d = defaults();
        String extensions = host.setting("mail.quarantine.extensions").orElse(null);
        return new MailProtection(number(host, "mail.loop.sender-per-hour", d.senderPerHour()),
                number(host, "mail.loop.cooldown-minutes", d.cooldownMinutes()),
                number(host, "mail.loop.identity-per-hour", d.identityPerHour()),
                number(host, "mail.max-hops", d.maxHops()),
                extensions == null ? d.heldExtensions() : Arrays.asList(extensions.split("[,;\\s]+")));
    }

    private static int number(MessagingHost host, String name, int fallback) {
        try {
            return host.setting(name).map(String::strip).map(Integer::parseInt).filter(v -> v > 0).orElse(fallback);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
