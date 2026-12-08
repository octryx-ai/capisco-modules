package ai.octryx.capisco.modules.mail.route;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.modules.mail.parse.MailClass;
import ai.octryx.capisco.modules.mail.store.Values;

import java.util.*;

/**
 * One routing rule: conditions on the receiving mailbox, the addresses we were reached at, the sender, a text field
 * and the mail class (personal only when none is listed), and what to do when all hold. Rules run by priority,
 * lowest first, and one in simulation only reports what it would do.
 */
public record RoutingRule(String id, String name, int priority, boolean enabled, boolean simulate, List<Long> accounts,
                          List<String> aliases, List<String> senders, String field, List<String> contains,
                          Set<MailClass> classes, Action action, Long target, int version) {

    /** What a matching rule does. */
    public enum Action { PLACE, REVIEW, IGNORE }

    public static List<SettingField> fields() {
        return List.of(SettingField.text("name", "mail.field.name", true),
                new SettingField("priority", "mail.route.priority", SettingField.Type.NUMBER, true, List.of(), "100",
                        "mail.route.priority.help"),
                SettingField.select("mode", "mail.route.mode", List.of(SettingField.option("apply", "Apply"),
                        SettingField.option("simulate", "Simulate: only note what it would do"),
                        SettingField.option("off", "Off")), "apply"),
                optional("accounts", "mail.route.accounts"),
                optional("aliases", "mail.route.aliases"),
                optional("senders", "mail.route.senders"),
                optional("field", "mail.route.field"),
                optional("contains", "mail.route.contains"),
                optional("classes", "mail.route.classes"),
                SettingField.select("action", "mail.route.action", List.of(SettingField.option("place", "Start a conversation"),
                        SettingField.option("review", "Send to review"), SettingField.option("ignore", "Ignore")), "place"),
                optional("target", "mail.route.target"));
    }

    private static SettingField optional(String name, String label) {
        return new SettingField(name, label, SettingField.Type.TEXT, false, List.of(), null, label + ".help");
    }

    public static RoutingRule from(StoredRecord record) {
        Map<String, Object> d = record.data();
        String mode = Values.text(d, "mode", "apply");
        Set<MailClass> classes = EnumSet.noneOf(MailClass.class);
        for (String c : Values.lowerList(d, "classes")) classes.add(MailClass.valueOf(c.toUpperCase(Locale.ROOT).replace('-', '_')));
        List<Long> accounts = Values.lowerList(d, "accounts").stream().map(Long::valueOf).toList();
        List<String> contains = Arrays.stream(Values.text(d, "contains", "").split("\\|")).map(String::strip)
                .filter(s -> !s.isEmpty()).map(s -> s.toLowerCase(Locale.ROOT)).toList();
        return new RoutingRule(record.key(), Values.text(d, "name", record.key()), Values.number(d, "priority", 100),
                !"off".equals(mode), "simulate".equals(mode), accounts, Values.lowerList(d, "aliases"),
                Values.lowerList(d, "senders"), Values.text(d, "field"), contains, classes,
                Action.valueOf(Values.text(d, "action", "place").toUpperCase(Locale.ROOT)),
                Values.optionalLong(d, "target"), Values.number(d, "_version", 1));
    }

    /** Why the rule matches, or empty with the first condition that fails in {@code failed}. */
    public Optional<String> match(RouteInput in, List<String> failed) {
        List<String> why = new ArrayList<>();
        if (!accounts.isEmpty()) {
            if (!accounts.contains(in.accountId())) return fail(failed, "received by mailbox " + in.accountId());
            why.add("mailbox " + in.accountId());
        }
        if (!aliases.isEmpty()) {
            Optional<String> hit = in.aliases().stream().filter(a -> aliases.stream().anyMatch(p -> AddressPattern.matches(p, a)))
                    .findFirst();
            if (hit.isEmpty()) return fail(failed, "no alias matches");
            why.add("alias " + hit.get());
        }
        if (!senders.isEmpty()) {
            if (senders.stream().noneMatch(p -> AddressPattern.matches(p, in.sender()))) {
                return fail(failed, "sender " + in.sender() + " does not match");
            }
            why.add("sender " + in.sender());
        }
        if (field != null && !contains.isEmpty()) {
            String value = in.field(field);
            String lower = value == null ? "" : value.toLowerCase(Locale.ROOT);
            Optional<String> hit = contains.stream().filter(lower::contains).findFirst();
            if (hit.isEmpty()) return fail(failed, field + " does not contain " + String.join(" or ", contains));
            why.add(field + " contains \"" + hit.get() + "\"");
        }
        Set<MailClass> wanted = classes.isEmpty() ? EnumSet.of(MailClass.PERSONAL) : classes;
        if (!wanted.contains(in.kind())) return fail(failed, "class " + in.kind() + " is not " + wanted);
        if (!classes.isEmpty()) why.add("class " + in.kind());
        return Optional.of(why.isEmpty() ? "matches every personal mail" : String.join(", ", why));
    }

    private static Optional<String> fail(List<String> failed, String reason) {
        if (failed != null) failed.add(reason);
        return Optional.empty();
    }

    /** Checks the form values: numbers, known classes and actions, a target where the action needs one. */
    public static void validate(Map<String, String> values) {
        try {
            Integer.parseInt(values.getOrDefault("priority", "100").strip());
            for (String c : Values.lowerList(values, "classes")) MailClass.valueOf(c.toUpperCase(Locale.ROOT).replace('-', '_'));
            for (String a : Values.lowerList(values, "accounts")) Long.parseLong(a);
            if (values.get("target") != null && !values.get("target").isBlank()) Long.parseLong(values.get("target").strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Check priority, mailbox ids and classes ("
                    + Arrays.toString(MailClass.values()).toLowerCase(Locale.ROOT) + ")");
        }
        String field = values.get("field");
        if (field != null && !field.isBlank() && !field.strip().toLowerCase(Locale.ROOT)
                .matches("subject|body|sender|sender-name|header:[a-z0-9-]{1,60}")) {
            throw new IllegalArgumentException("The field is subject, body, sender, sender-name or header:Name");
        }
        if ((field == null || field.isBlank()) != (values.get("contains") == null || values.get("contains").isBlank())) {
            throw new IllegalArgumentException("A field condition needs both the field and the text it contains");
        }
    }
}
