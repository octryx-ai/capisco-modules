package ai.octryx.capisco.modules.mail.quarantine;

import ai.octryx.capisco.moduleapi.messaging.InboundAttachment;
import ai.octryx.capisco.modules.mail.MailProtection;
import ai.octryx.capisco.modules.mail.parse.ParsedMail;
import ai.octryx.capisco.modules.mail.thread.MailboxPolicy;

import java.util.Locale;
import java.util.Optional;

/**
 * Decides whether a readable mail looks dangerous enough to hold for a person: too many relays (a loop), a failed
 * DMARC or SPF check reported by the mailbox's own trusted server, or a file that is a program or hides its type.
 * Authentication results of any other server are ignored, because a sender can write them itself.
 */
public final class SuspicionCheck {

    private SuspicionCheck() {
    }

    public static Optional<String> inspect(ParsedMail mail, MailboxPolicy policy, MailProtection limits) {
        int hops = mail.trace().hops();
        if (hops > limits.maxHops()) {
            return Optional.of("the mail passed " + hops + " relays (more than " + limits.maxHops() + "): a possible loop");
        }
        if (policy.trustedAuthServer() != null) {
            for (String result : mail.trace().authenticationResults()) {
                Optional<String> failed = failedAuthentication(result, policy.trustedAuthServer());
                if (failed.isPresent()) return failed;
            }
        }
        for (InboundAttachment file : mail.attachments()) {
            Optional<String> held = heldFile(file, limits);
            if (held.isPresent()) return held;
        }
        return Optional.empty();
    }

    static Optional<String> failedAuthentication(String result, String trustedServer) {
        String lower = result.toLowerCase(Locale.ROOT);
        int semicolon = lower.indexOf(';');
        String server = (semicolon < 0 ? lower : lower.substring(0, semicolon)).strip().split("\\s+")[0];
        if (!server.equals(trustedServer)) return Optional.empty();
        if (lower.contains("dmarc=fail")) return Optional.of("DMARC failed according to " + trustedServer);
        if (lower.contains("spf=fail") && !lower.contains("dkim=pass")) {
            return Optional.of("SPF failed and no DKIM signature passed according to " + trustedServer);
        }
        return Optional.empty();
    }

    static Optional<String> heldFile(InboundAttachment file, MailProtection limits) {
        String name = file.filename() == null ? "" : file.filename();
        if (name.chars().anyMatch(c -> c == 0x202E || c == 0x202D || c == 0x2066 || c == 0x2067 || c == 0x2068)) {
            return Optional.of("the file name " + name + " hides its real type");
        }
        String clean = name.strip().replaceAll("[.\\s]+$", "").toLowerCase(Locale.ROOT);
        int dot = clean.lastIndexOf('.');
        if (dot >= 0 && limits.heldExtensions().contains(clean.substring(dot + 1))) {
            return Optional.of("the file " + name + " has a held type (." + clean.substring(dot + 1) + ")");
        }
        if (program(file.content())) return Optional.of("the file " + name + " is a program, judged by its content");
        return Optional.empty();
    }

    /** Executable formats by their first bytes: Windows, ELF, Mach-O and Java classes. */
    static boolean program(byte[] content) {
        if (content == null || content.length < 4) return false;
        int b0 = content[0] & 0xff, b1 = content[1] & 0xff, b2 = content[2] & 0xff, b3 = content[3] & 0xff;
        if (b0 == 'M' && b1 == 'Z') return true;
        if (b0 == 0x7f && b1 == 'E' && b2 == 'L' && b3 == 'F') return true;
        int magic = (b0 << 24) | (b1 << 16) | (b2 << 8) | b3;
        return magic == 0xFEEDFACE || magic == 0xFEEDFACF || magic == 0xCEFAEDFE || magic == 0xCFFAEDFE
                || magic == 0xCAFEBABE;
    }
}
