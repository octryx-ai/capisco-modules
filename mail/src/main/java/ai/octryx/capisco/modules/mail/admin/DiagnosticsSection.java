package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.admin.AdminCaller;
import ai.octryx.capisco.moduleapi.admin.AdminSection;
import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.store.Values;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only technical history, newest first: polls, parsing, thread decisions, delivery reports, send attempts and
 * OAuth events. It never shows message bodies or secrets.
 */
final class DiagnosticsSection implements AdminSection {

    private final MailModule module;

    DiagnosticsSection(MailModule module) {
        this.module = module;
    }

    @Override public String id() { return "mail.diagnostics"; }

    @Override public String group() { return RecordSection.GROUP; }

    @Override public String label() { return "mail.section.diagnostics"; }

    @Override public String description() { return "mail.section.diagnostics.description"; }

    @Override public List<SettingField> fields() { return List.of(); }

    @Override
    public List<AdminColumn> columns() {
        return List.of(new AdminColumn("at", "mail.column.at"), new AdminColumn("kind", "mail.column.kind"),
                new AdminColumn("account", "mail.column.account"), new AdminColumn("subject", "mail.column.subject"),
                new AdminColumn("reference", "mail.column.reference"), new AdminColumn("outcome", "mail.column.outcome"),
                new AdminColumn("detail", "mail.column.detail"));
    }

    @Override
    public List<AdminRow> rows(AdminCaller caller) {
        return module.diagnostics().latest(200).stream().map(r -> {
            Map<String, Object> cells = new LinkedHashMap<>();
            for (String key : List.of("at", "kind", "account", "subject", "reference", "outcome", "detail")) {
                String value = Values.text(r.data(), key, "");
                cells.put(key, "at".equals(key) ? DisplayNames.time(value) : value);
            }
            return new AdminRow(r.key(), cells, Map.of(), List.of());
        }).toList();
    }
}
