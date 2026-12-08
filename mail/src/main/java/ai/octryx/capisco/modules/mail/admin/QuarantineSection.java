package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.admin.ActionResult;
import ai.octryx.capisco.moduleapi.admin.AdminAction;
import ai.octryx.capisco.moduleapi.admin.AdminCaller;
import ai.octryx.capisco.moduleapi.admin.AdminSection;
import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.intake.IntakeProcessor;
import ai.octryx.capisco.modules.mail.quarantine.Quarantine;
import ai.octryx.capisco.modules.mail.store.Values;

import java.util.*;

/**
 * Held mail: too large, broken or suspicious, with the reason. An administrator releases it in a mode its reason
 * allows or discards it; nothing is ever sent back to the sender.
 */
final class QuarantineSection implements AdminSection {

    private static final Map<Quarantine.Reason, String> REASONS = Map.of(Quarantine.Reason.OVERSIZED, "Too large",
            Quarantine.Reason.BROKEN, "Unreadable", Quarantine.Reason.SUSPICIOUS, "Suspicious");

    private final MailModule module;

    QuarantineSection(MailModule module) {
        this.module = module;
    }

    @Override public String id() { return "mail.quarantine"; }

    @Override public String group() { return RecordSection.GROUP; }

    @Override public String label() { return "mail.section.quarantine"; }

    @Override public String description() { return "mail.section.quarantine.description"; }

    @Override public List<SettingField> fields() { return List.of(); }

    @Override
    public List<AdminColumn> columns() {
        return List.of(new AdminColumn("at", "mail.column.at"), new AdminColumn("mailbox", "mail.route.mailbox"),
                new AdminColumn("from", "mail.column.from"), new AdminColumn("subject", "mail.column.subject"),
                new AdminColumn("reason", "mail.column.reason"), new AdminColumn("size", "mail.column.size"));
    }

    @Override
    public List<AdminAction> actions() {
        return List.of(new AdminAction("release", "mail.action.release", true, List.of(SettingField.select("mode",
                        "mail.field.releaseMode", List.of(
                                SettingField.option(IntakeProcessor.RELEASE_WITHOUT_FILES, "Without its files"),
                                SettingField.option(IntakeProcessor.RELEASE_AS_IS, "As it is, with its files"),
                                SettingField.option(IntakeProcessor.RELEASE_DEGRADED, "As plain text")),
                        IntakeProcessor.RELEASE_WITHOUT_FILES)), null),
                new AdminAction("discard", "mail.action.discard", true, List.of(), "mail.action.discard.confirm"));
    }

    @Override
    public List<AdminRow> rows(AdminCaller caller) {
        return module.quarantine().open().stream().map(item -> {
            var d = item.data();
            Quarantine.Reason reason = Quarantine.Reason.valueOf(Values.text(d, "reason"));
            long account = Values.longNumber(d, "account", -1);
            Map<String, Object> cells = new LinkedHashMap<>();
            cells.put("at", DisplayNames.time(Values.text(d, "at")));
            cells.put("mailbox", module.mailboxes().account(account).map(a -> a.name()).orElse("mailbox " + account));
            cells.put("from", Values.text(d, "from", ""));
            cells.put("subject", Values.text(d, "subject", ""));
            cells.put("reason", REASONS.get(reason) + ": " + Values.text(d, "detail", ""));
            long size = Values.longNumber(d, "size", 0);
            cells.put("size", size < 1024 ? size + " B" : size < 1 << 20 ? size / 1024 + " KB" : size / (1 << 20) + " MB");
            return new AdminRow(item.key(), cells, Map.of(), List.of("release", "discard"));
        }).toList();
    }

    @Override
    public ActionResult run(AdminCaller caller, String action, String id, Map<String, String> input) {
        try {
            if ("discard".equals(action)) {
                module.quarantineDecisions().discard(id, caller.username());
                return ActionResult.done("Discarded");
            }
            if (!"release".equals(action)) return ActionResult.failed("Unknown action");
            return ActionResult.done(module.quarantineDecisions().release(id, Values.text(input, "mode",
                    IntakeProcessor.RELEASE_WITHOUT_FILES), caller.username()));
        } catch (RuntimeException e) {
            return ActionResult.failed(String.valueOf(e.getMessage()));
        }
    }
}
