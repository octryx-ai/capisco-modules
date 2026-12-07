package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.admin.ActionResult;
import ai.octryx.capisco.moduleapi.admin.AdminAction;
import ai.octryx.capisco.moduleapi.admin.AdminCaller;
import ai.octryx.capisco.moduleapi.admin.AdminSection;
import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.config.SignatureRule;
import ai.octryx.capisco.modules.mail.store.ConfigRecords;
import ai.octryx.capisco.modules.mail.store.Values;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every user's own mail signature, on their profile. It is used in mail they send unless an administrator locks
 * personal signatures in the workspace; a user only ever sees and changes their own.
 */
final class PersonalSignatureSection implements AdminSection {

    private final MailModule module;
    private final ConfigRecords records;

    PersonalSignatureSection(MailModule module) {
        this.module = module;
        this.records = module.personalSignatures();
    }

    @Override public String id() { return "mail.personal-signature"; }

    @Override public String group() { return RecordSection.GROUP; }

    @Override public String label() { return "mail.section.personalSignature"; }

    @Override public String description() { return "mail.section.personalSignature.description"; }

    @Override public Audience audience() { return Audience.SELF; }

    @Override
    public List<SettingField> fields() {
        return List.of(new SettingField("text", "mail.field.signatureText", SettingField.Type.MULTILINE, true, List.of(),
                null, "mail.field.signatureText.help"));
    }

    @Override
    public List<AdminColumn> columns() {
        return List.of(new AdminColumn("text", "mail.field.signatureText"), new AdminColumn("locked", "mail.column.lockedIn"));
    }

    @Override
    public List<AdminAction> actions() {
        return List.of(AdminAction.row("preview", "mail.action.preview"));
    }

    @Override
    public List<AdminRow> rows(AdminCaller caller) {
        return records.find(caller.username()).map(r -> {
            Map<String, Object> cells = new LinkedHashMap<>();
            cells.put("text", Values.text(r.data(), "text", ""));
            cells.put("locked", String.join(", ", module.signatureRules().all().stream().map(SignatureRule::from)
                    .filter(SignatureRule::lockPersonal).map(s -> String.valueOf(s.workspaceId())).toList()));
            return List.of(new AdminRow(caller.username(), cells, ConfigRecords.values(r), List.of("preview")));
        }).orElse(List.of());
    }

    @Override
    public String save(AdminCaller caller, String id, Map<String, String> values) {
        if (values.getOrDefault("text", "").length() > 4000) throw new IllegalArgumentException("The signature is too long");
        return records.save(caller.username(), values, null);
    }

    @Override
    public void delete(AdminCaller caller, String id) {
        records.delete(caller.username());
    }

    @Override
    public ActionResult run(AdminCaller caller, String action, String id, Map<String, String> input) {
        String text = records.find(caller.username()).map(r -> Values.text(r.data(), "text", "")).orElse("");
        return SignaturesSection.preview(module, text, caller.username(), null);
    }
}
