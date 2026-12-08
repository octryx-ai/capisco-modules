package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.admin.ActionResult;
import ai.octryx.capisco.moduleapi.admin.AdminAction;
import ai.octryx.capisco.moduleapi.admin.AdminCaller;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.intake.Mailbox;
import ai.octryx.capisco.modules.mail.parse.MailClass;
import ai.octryx.capisco.modules.mail.route.RouteDecision;
import ai.octryx.capisco.modules.mail.route.RouteInput;
import ai.octryx.capisco.modules.mail.route.RoutingRule;
import ai.octryx.capisco.modules.mail.store.Values;

import java.util.*;

/**
 * Routing rules for mail that answers no conversation: which mailbox gets the new conversation, or review, or
 * nothing. "Try rules" shows for a sample mail which rule would decide and why, without placing anything.
 */
final class RoutingRulesSection extends RecordSection {

    RoutingRulesSection(MailModule module) {
        super(module, module.routingRules());
    }

    @Override public String id() { return "mail.routing"; }

    @Override public String label() { return "mail.section.routing"; }

    @Override public String description() { return "mail.section.routing.description"; }

    private List<String> mailboxOptions() {
        return module.mailboxes().accounts().stream()
                .map(a -> SettingField.option(String.valueOf(a.id()), a.name())).toList();
    }

    @Override
    public List<SettingField> fields() {
        List<SettingField> out = new ArrayList<>();
        for (SettingField f : RoutingRule.fields()) {
            out.add("target".equals(f.name()) ? new SettingField("target", f.label(), SettingField.Type.SELECT, false,
                    mailboxOptions(), null, "mail.route.target.help") : f);
        }
        return out;
    }

    @Override
    public List<AdminColumn> columns() {
        return List.of(new AdminColumn("priority", "mail.route.priority"), new AdminColumn("name", "mail.field.name"),
                new AdminColumn("when", "mail.route.when"), new AdminColumn("then", "mail.route.then"),
                new AdminColumn("mode", "mail.route.mode"));
    }

    @Override
    public List<AdminAction> actions() {
        return List.of(new AdminAction("try", "mail.action.tryRules", false, List.of(
                SettingField.select("mailbox", "mail.route.mailbox", mailboxOptions(), null),
                SettingField.text("sender", "mail.route.sampleSender", true),
                SettingField.text("to", "mail.route.sampleTo", false),
                SettingField.text("subject", "mail.column.subject", false),
                SettingField.select("class", "mail.route.sampleClass", Arrays.stream(MailClass.values())
                        .filter(c -> c != MailClass.DELIVERY_REPORT).map(c -> c.name().toLowerCase(Locale.ROOT))
                        .toList(), "personal")), null));
    }

    @Override
    Map<String, Object> cells(StoredRecord record) {
        RoutingRule rule = RoutingRule.from(record);
        List<String> when = new ArrayList<>();
        if (!rule.accounts().isEmpty()) when.add("mailbox " + rule.accounts());
        if (!rule.aliases().isEmpty()) when.add("to " + String.join(", ", rule.aliases()));
        if (!rule.senders().isEmpty()) when.add("from " + String.join(", ", rule.senders()));
        if (rule.field() != null && !rule.contains().isEmpty()) {
            when.add(rule.field() + " contains " + String.join(" or ", rule.contains()));
        }
        if (!rule.classes().isEmpty()) when.add("class " + rule.classes());
        String then = switch (rule.action()) {
            case PLACE -> "new conversation in " + (rule.target() == null ? "the receiving mailbox" : mailboxName(rule.target()));
            case REVIEW -> "review";
            case IGNORE -> "ignore";
        };
        Map<String, Object> cells = new LinkedHashMap<>();
        cells.put("priority", rule.priority());
        cells.put("name", rule.name());
        cells.put("when", when.isEmpty() ? "every personal mail" : String.join("; ", when));
        cells.put("then", then);
        cells.put("mode", !rule.enabled() ? "Off" : rule.simulate() ? "Simulation" : "Applies");
        return cells;
    }

    private String mailboxName(long id) {
        return module.mailboxes().name(id);
    }

    @Override
    void validate(String id, Map<String, String> values) {
        RoutingRule.validate(values);
        String action = Values.text(values, "action", "place");
        Long target = Values.optionalLong(values, "target");
        if (target != null && module.mailboxes().account(target).isEmpty()) {
            throw new IllegalArgumentException("Choose an existing mailbox as target");
        }
        if (!"place".equals(action) && target != null) {
            throw new IllegalArgumentException("Only rules that place mail have a target");
        }
    }

    @Override
    public String save(AdminCaller caller, String id, Map<String, String> values) {
        Map<String, String> versioned = new LinkedHashMap<>(values);
        int version = id == null ? 0 : Values.number(records.require(id).data(), "_version", 1);
        versioned.put("_version", String.valueOf(version + 1));
        if (id != null) records.require(id);
        validate(id, versioned);
        return records.save(id, versioned, null);
    }

    @Override
    public ActionResult run(AdminCaller caller, String action, String id, Map<String, String> input) {
        if (!"try".equals(action)) return ActionResult.failed("Unknown action");
        try {
            long accountId = Values.longNumber(input, "mailbox", -1);
            Mailbox mailbox = module.mailboxes().find(accountId)
                    .orElseThrow(() -> new IllegalArgumentException("Choose a mailbox"));
            String sender = Values.text(input, "sender", "").toLowerCase(Locale.ROOT);
            List<String> to = Values.lowerList(input, "to");
            MailClass kind = MailClass.valueOf(Values.text(input, "class", "personal").toUpperCase(Locale.ROOT));
            List<String> trace = new ArrayList<>();
            RouteDecision decision = module.router().route(mailbox, new RouteInput(accountId, to, sender, null,
                    Values.text(input, "subject", ""), "", kind, null), trace);
            return new ActionResult(true, decision.describe(module.mailboxes()::name), null, null, trace);
        } catch (RuntimeException e) {
            return ActionResult.failed(String.valueOf(e.getMessage()));
        }
    }
}
