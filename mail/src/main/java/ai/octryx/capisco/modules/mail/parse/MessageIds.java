package ai.octryx.capisco.modules.mail.parse;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Message ids out of folded headers (RFC 5322 section 3.6.4): every {@code <id>} in order, exactly as written, without
 * comments or whitespace, duplicates dropped. Without any bracketed id, bare {@code local@domain} tokens count.
 */
public final class MessageIds {

    private static final Pattern ID = Pattern.compile("<([^<>\\s\"()]{1,500}@[^<>\\s\"()]{1,500})>");
    private static final Pattern BARE = Pattern.compile("[^<>\\s\"(),;]{1,500}@[^<>\\s\"(),;]{1,500}");

    private MessageIds() {
    }

    public static List<String> parse(String header) {
        if (header == null) return List.of();
        String unfolded = header.replaceAll("\\r?\\n[ \\t]+", " ").replaceAll("\\([^()]*\\)", " ");
        LinkedHashSet<String> out = new LinkedHashSet<>();
        Matcher m = ID.matcher(unfolded);
        while (m.find()) out.add("<" + m.group(1) + ">");
        if (out.isEmpty()) {
            for (String token : unfolded.split("[\\s,;]+")) {
                if (BARE.matcher(token).matches()) out.add("<" + token + ">");
            }
        }
        return List.copyOf(out);
    }

    public static String first(String header) {
        List<String> ids = parse(header);
        return ids.isEmpty() ? null : ids.getFirst();
    }

    /**
     * The References of an answer: the parent's chain plus the parent, without duplicates, at most {@code max} ids,
     * keeping the first (the root) and the most recent ones.
     */
    public static List<String> chain(List<String> parentReferences, String parentId, int max) {
        LinkedHashSet<String> ids = new LinkedHashSet<>(parentReferences);
        if (parentId != null) {
            ids.remove(parentId);
            ids.add(parentId);
        }
        List<String> all = new ArrayList<>(ids);
        if (all.size() <= max) return all;
        List<String> out = new ArrayList<>();
        out.add(all.getFirst());
        out.addAll(all.subList(all.size() - (max - 1), all.size()));
        return out;
    }
}
