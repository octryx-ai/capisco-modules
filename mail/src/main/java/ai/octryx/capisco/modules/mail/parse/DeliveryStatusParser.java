package ai.octryx.capisco.modules.mail.parse;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reads the {@code message/delivery-status} body of a report (RFC 3464): a per-message field group followed by one
 * group per recipient, groups separated by empty lines, header-style fields that may be folded.
 */
final class DeliveryStatusParser {

    private DeliveryStatusParser() {
    }

    static DeliveryReport parse(String body, String originalMessageId) {
        List<Map<String, String>> groups = groups(body);
        String envelope = groups.isEmpty() ? null : groups.getFirst().get("original-envelope-id");
        List<DeliveryReport.Recipient> recipients = new ArrayList<>();
        for (Map<String, String> group : groups) {
            String address = group.getOrDefault("final-recipient", group.get("original-recipient"));
            String action = group.get("action");
            if (address == null || action == null) continue;
            recipients.add(new DeliveryReport.Recipient(DeliveryReport.Recipient.clean(address),
                    action.strip().toLowerCase(Locale.ROOT), firstWord(group.get("status")),
                    group.get("diagnostic-code")));
        }
        return new DeliveryReport(originalMessageId, envelope, recipients);
    }

    private static List<Map<String, String>> groups(String body) {
        List<Map<String, String>> out = new ArrayList<>();
        Map<String, String> current = new LinkedHashMap<>();
        String lastKey = null;
        for (String line : body.replace("\r\n", "\n").split("\n")) {
            if (line.isBlank()) {
                if (!current.isEmpty()) out.add(current);
                current = new LinkedHashMap<>();
                lastKey = null;
            } else if ((line.startsWith(" ") || line.startsWith("\t")) && lastKey != null) {
                current.put(lastKey, current.get(lastKey) + " " + line.strip());
            } else {
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                lastKey = line.substring(0, colon).strip().toLowerCase(Locale.ROOT);
                current.put(lastKey, line.substring(colon + 1).strip());
            }
            if (out.size() > 200) break;
        }
        if (!current.isEmpty()) out.add(current);
        return out;
    }

    private static String firstWord(String value) {
        if (value == null) return null;
        String v = value.strip();
        int space = v.indexOf(' ');
        return space > 0 ? v.substring(0, space) : v;
    }
}
