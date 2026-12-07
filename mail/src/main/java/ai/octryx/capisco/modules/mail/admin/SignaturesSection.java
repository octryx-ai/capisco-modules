package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.admin.ActionResult;
import ai.octryx.capisco.moduleapi.admin.AdminAction;
import ai.octryx.capisco.moduleapi.admin.AdminCaller;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.config.SignatureRule;
import ai.octryx.capisco.modules.mail.send.Placeholders;

import java.util.*;

/**
 * Signatures administrators keep: one default per workspace (which can lock personal signatures) and team rules.
 * Preview fills the placeholders for the administrator and lists those without a value.
 */
final class SignaturesSection extends RecordSection {

    SignaturesSection(MailModule module) {
        super(module, module.signatureRules());
    }

    @Override public String id() { return "mail.signatures"; }

    @Override public String label() { return "mail.section.signatures"; }

    @Override public String description() { return "mail.section.signatures.description"; }

    @Override
    public List<SettingField> fields() {
        return List.of(SettingField.text("name", "mail.field.name", true),
                SettingField.select("scope", "mail.field.scope", List.of("workspace", "team"), "workspace"),
                SettingField.workspace("workspaceId", "mail.field.workspaceId", true),
                new SettingField("team", "mail.field.team", SettingField.Type.TEXT, false, List.of(), null,
                        "mail.field.team.help"),
                new SettingField("text", "mail.field.signatureText", SettingField.Type.MULTILINE, true, List.of(), null,
                        "mail.field.signatureText.help"),
                new SettingField("lockPersonal", "mail.field.lockPersonal", SettingField.Type.BOOLEAN, false, List.of(),
                        "false", "mail.field.lockPersonal.help"));
    }

    @Override
    public List<AdminColumn> columns() {
        return List.of(new AdminColumn("name", "mail.field.name"), new AdminColumn("applies", "mail.column.applies"),
                new AdminColumn("personal", "mail.column.personal"));
    }

    @Override
    public List<AdminAction> actions() {
        return List.of(AdminAction.row("preview", "mail.action.preview"));
    }

    @Override
    Map<String, Object> cells(StoredRecord record) {
        SignatureRule r = SignatureRule.from(record);
        Map<String, Object> cells = new LinkedHashMap<>();
        cells.put("name", r.name());
        cells.put("applies", DisplayNames.workspace(module.host(), r.workspaceId())
                + (SignatureRule.TEAM.equals(r.scope()) ? " · " + r.team() : ""));
        cells.put("personal", SignatureRule.WORKSPACE.equals(r.scope()) ? (r.lockPersonal() ? "locked" : "allowed") : "");
        return cells;
    }

    @Override
    void validate(String id, Map<String, String> values) {
        boolean team = "team".equals(values.get("scope"));
        if (team && (values.get("team") == null || values.get("team").isBlank())) {
            throw new IllegalArgumentException("A team rule names its team");
        }
        if (!team) {
            boolean another = records.all().stream().map(SignatureRule::from)
                    .anyMatch(r -> !r.id().equals(id) && SignatureRule.WORKSPACE.equals(r.scope())
                            && String.valueOf(r.workspaceId()).equals(values.get("workspaceId")));
            if (another) throw new IllegalArgumentException("This workspace already has a default signature");
        }
        if (values.getOrDefault("text", "").length() > 4000) throw new IllegalArgumentException("The signature is too long");
    }

    @Override
    public ActionResult run(AdminCaller caller, String action, String id, Map<String, String> input) {
        SignatureRule rule = SignatureRule.from(records.require(id));
        return preview(module, rule.text(), caller.username(), rule.workspaceId());
    }

    /** The filled text for the caller and the placeholders without a value. */
    static ActionResult preview(MailModule module, String text, String username, Long workspaceId) {
        var values = module.signatures().values(null, username, "C-EXAMPLE1");
        values.putIfAbsent("identity.name", "(identity name)");
        values.putIfAbsent("identity.from", "(identity address)");
        Placeholders.Rendered rendered = Placeholders.render(text, values);
        List<String> details = new ArrayList<>();
        if (!rendered.missing().isEmpty()) details.add("Without a value: " + String.join(", ", rendered.missing()));
        if (workspaceId != null && module.signatures().lockedIn(workspaceId)) {
            details.add("Personal signatures are locked in workspace " + workspaceId);
        }
        details.add("Placeholders: " + String.join(", ", Placeholders.KNOWN.stream().map(p -> "{{" + p + "}}").toList()));
        String html = module.bodyRenderer().signature(text, values);
        return new ActionResult(true, null, null, module.bodyRenderer().plainSignature(html), details, html);
    }
}
