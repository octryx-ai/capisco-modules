package ai.octryx.capisco.modules.mail.send;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fills {@code {{name}}} placeholders of signatures and mail texts, {@code {{record.<field>}}} with the fields of the
 * conversation's record. A placeholder without a value is left empty and reported, so the preview can show it.
 */
public final class Placeholders {

    public static final List<String> KNOWN = List.of("user.name", "user.email", "user.username", "identity.name",
            "identity.from", "conversation.reference", "date", "record.<field>");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([a-zA-Z][a-zA-Z0-9._-]{0,60})\\s*}}");

    /** The filled text and the placeholders that had no value. */
    public record Rendered(String text, List<String> missing) {
    }

    private Placeholders() {
    }

    public static Rendered render(String template, Map<String, String> values) {
        if (template == null) return new Rendered("", List.of());
        LinkedHashSet<String> missing = new LinkedHashSet<>();
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String value = values.get(m.group(1));
            if (value == null || value.isBlank()) {
                missing.add(m.group(1));
                value = "";
            }
            m.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        m.appendTail(out);
        return new Rendered(out.toString(), new ArrayList<>(missing));
    }
}
