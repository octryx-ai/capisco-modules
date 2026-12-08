package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.admin.ActionResult;
import ai.octryx.capisco.moduleapi.admin.AdminAction;
import ai.octryx.capisco.moduleapi.admin.AdminCaller;
import ai.octryx.capisco.moduleapi.admin.AdminSection;
import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.store.Values;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The internal review queue: received mail the module did not place by itself, with the reason and the candidate
 * conversations. An administrator places it into a conversation, into a new one, or discards it.
 */
final class ReviewSection implements AdminSection {

    private final MailModule module;

    ReviewSection(MailModule module) {
        this.module = module;
    }

    @Override public String id() { return "mail.review"; }

    @Override public String group() { return RecordSection.GROUP; }

    @Override public String label() { return "mail.section.review"; }

    @Override public String description() { return "mail.section.review.description"; }

    @Override public List<SettingField> fields() { return List.of(); }

    @Override
    public List<AdminColumn> columns() {
        return List.of(new AdminColumn("at", "mail.column.at"), new AdminColumn("from", "mail.column.from"),
                new AdminColumn("subject", "mail.column.subject"), new AdminColumn("reason", "mail.column.reason"),
                new AdminColumn("candidates", "mail.column.candidates"));
    }

    @Override
    public List<AdminAction> actions() {
        return List.of(new AdminAction("assign", "mail.action.assign", true,
                        List.of(SettingField.text("conversation", "mail.field.conversation", true)), null),
                AdminAction.row("new", "mail.action.newConversation"),
                new AdminAction("discard", "mail.action.discard", true, List.of(), "mail.action.discard.confirm"));
    }

    @Override
    public List<AdminRow> rows(AdminCaller caller) {
        return module.review().open().stream().map(item -> {
            var d = item.data();
            Map<String, Object> cells = new LinkedHashMap<>();
            cells.put("at", DisplayNames.time(Values.text(d, "at")));
            cells.put("from", Values.text(d, "from", ""));
            cells.put("subject", Values.text(d, "subject", ""));
            cells.put("reason", Values.text(d, "reason"));
            cells.put("candidates", String.join(", ", Values.strings(d, "candidates")));
            return new AdminRow(item.key(), cells, Map.of(), List.of("assign", "new", "discard"));
        }).toList();
    }

    @Override
    public ActionResult run(AdminCaller caller, String action, String id, Map<String, String> input) {
        try {
            return switch (action) {
                case "assign" -> ActionResult.done("Placed in "
                        + module.decisions().place(id, input.get("conversation"), caller.username()));
                case "new" -> ActionResult.done("Placed in new conversation "
                        + module.decisions().place(id, null, caller.username()));
                case "discard" -> {
                    module.decisions().discard(id, caller.username());
                    yield ActionResult.done("Discarded");
                }
                default -> ActionResult.failed("Unknown action");
            };
        } catch (RuntimeException e) {
            return ActionResult.failed(String.valueOf(e.getMessage()));
        }
    }
}
