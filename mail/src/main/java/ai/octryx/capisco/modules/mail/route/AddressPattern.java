package ai.octryx.capisco.modules.mail.route;

import java.util.Locale;

/**
 * Address patterns of routing rules: a full address, a domain ({@code example.test} or {@code @example.test}, which
 * also covers its subdomains), or a pattern with {@code *} for any characters. Matching ignores case.
 */
public final class AddressPattern {

    private AddressPattern() {
    }

    public static boolean matches(String pattern, String address) {
        if (pattern == null || address == null) return false;
        String p = pattern.strip().toLowerCase(Locale.ROOT);
        String a = address.strip().toLowerCase(Locale.ROOT);
        if (p.isEmpty()) return false;
        if (p.contains("*")) return glob(p, 0, a, 0);
        if (p.contains("@") && !p.startsWith("@")) return p.equals(a);
        String domain = p.startsWith("@") ? p.substring(1) : p;
        int at = a.lastIndexOf('@');
        String host = at < 0 ? a : a.substring(at + 1);
        return host.equals(domain) || host.endsWith("." + domain);
    }

    /** Glob matching with {@code *} only, without regular expressions, so no pattern can run long. */
    private static boolean glob(String p, int pi, String a, int ai) {
        int star = -1;
        int mark = 0;
        while (ai < a.length()) {
            if (pi < p.length() && p.charAt(pi) == a.charAt(ai)) {
                pi++;
                ai++;
            } else if (pi < p.length() && p.charAt(pi) == '*') {
                star = pi++;
                mark = ai;
            } else if (star >= 0) {
                pi = star + 1;
                ai = ++mark;
            } else {
                return false;
            }
        }
        while (pi < p.length() && p.charAt(pi) == '*') pi++;
        return pi == p.length();
    }
}
