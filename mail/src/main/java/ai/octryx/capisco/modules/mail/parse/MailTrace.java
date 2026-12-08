package ai.octryx.capisco.modules.mail.parse;

import java.util.List;
import java.util.Map;

/**
 * What a received message says about its way to us and about how well it could be read: the addresses it was
 * delivered to, the relay count, authentication results, all headers (decoded, first value each), a fingerprint of
 * the message without trace headers, and the problems met while reading it.
 */
public record MailTrace(List<String> deliveredTo, int hops, List<String> authenticationResults,
                        Map<String, String> headers, String fingerprint, List<String> problems) {

    public MailTrace {
        deliveredTo = List.copyOf(deliveredTo);
        authenticationResults = List.copyOf(authenticationResults);
        headers = Map.copyOf(headers);
        problems = List.copyOf(problems);
    }

    /** A trace with nothing known but a fingerprint, for messages built in code. */
    public static MailTrace of(String fingerprint) {
        return new MailTrace(List.of(), 0, List.of(), Map.of(), fingerprint, List.of());
    }

    public String header(String name) {
        return name == null ? null : headers.get(name.toLowerCase(java.util.Locale.ROOT));
    }
}
