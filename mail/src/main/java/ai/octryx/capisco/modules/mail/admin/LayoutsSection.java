package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.admin.ActionResult;
import ai.octryx.capisco.moduleapi.admin.AdminAction;
import ai.octryx.capisco.moduleapi.admin.AdminCaller;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.config.MailIdentity;
import ai.octryx.capisco.modules.mail.config.SmtpProfile;
import ai.octryx.capisco.modules.mail.html.MailLayout;
import ai.octryx.capisco.modules.mail.store.Values;

import java.util.List;
import java.util.Map;
import java.util.Objects;

final class LayoutsSection extends RecordSection {

    private static final String SAMPLE_REFERENCE = "C-EXAMPLE1";
    private static final String SAMPLE_MESSAGE = "<div>Thanks for getting in touch.<br>We’ll follow up shortly.</div>";

    LayoutsSection(MailModule module) {
        super(module, module.layouts());
    }

    @Override public String id() { return "mail.layouts"; }

    @Override public String label() { return "mail.section.layouts"; }

    @Override public String description() { return "mail.section.layouts.description"; }

    @Override
    public List<SettingField> fields() {
        return List.of(SettingField.text("name", "mail.field.name", true),
                SettingField.workspace("workspaceId", "mail.field.workspaceId", true),
                new SettingField("identity", "mail.field.layoutIdentity", SettingField.Type.SELECT, false,
                        DisplayNames.options(module.identities()), null, "mail.field.layoutIdentity.help"),
                new SettingField("template", "mail.field.htmlTemplate", SettingField.Type.MULTILINE, true, List.of(),
                        MailLayout.DEFAULT_TEMPLATE, "mail.field.htmlTemplate.help"),
                SettingField.text("logoUrl", "mail.field.logoUrl", false),
                new SettingField("accent", "mail.field.accent", SettingField.Type.TEXT, false, List.of(), "#28646d", null),
                new SettingField("footer", "mail.field.footer", SettingField.Type.MULTILINE, false, List.of(), null, null));
    }

    private SettingField identityField() {
        return SettingField.select("identity", "mail.field.layoutIdentity", DisplayNames.options(module.identities()), null);
    }

    @Override
    public List<AdminColumn> columns() {
        return List.of(new AdminColumn("name", "mail.field.name"), new AdminColumn("workspace", "mail.field.workspaceId"),
                new AdminColumn("identity", "mail.field.layoutIdentity"));
    }

    @Override
    public List<AdminAction> actions() {
        return List.of(AdminAction.row("preview", "mail.action.preview"),
                new AdminAction("test-send", "mail.action.testSend", true,
                        List.of(identityField(), SettingField.text("to", "mail.field.testRecipient", true)), null));
    }

    @Override
    Map<String, Object> cells(StoredRecord record) {
        MailLayout layout = MailLayout.from(record);
        return Map.of("name", layout.name(), "workspace", DisplayNames.workspace(module.host(), layout.workspace()),
                "identity", DisplayNames.recordName(module.identities(), layout.identity()));
    }

    @Override
    void validate(String id, Map<String, String> values) {
        long workspace = Values.longNumber(values, "workspaceId", -1);
        if (workspace <= 0) throw new IllegalArgumentException("Choose a workspace");
        String identity = Values.text(values, "identity");
        if (identity != null) checkIdentity(MailIdentity.from(module.identities().require(identity)), workspace);
        String logoUrl = Values.text(values, "logoUrl");
        String logoAttachment = Values.text(values, "logoAttachment");
        if (logoUrl != null && logoAttachment != null) throw new IllegalArgumentException("Choose one logo source");
        if (logoUrl != null) module.bodyRenderer().validateLogoUrl(logoUrl);
        if (logoAttachment != null) module.bodyRenderer().inlineLogo(workspace, logoAttachment);
        if (!Values.text(values, "accent", "#28646d").matches("#[a-fA-F0-9]{6}")) {
            throw new IllegalArgumentException("Enter an accent colour such as #28646d");
        }
        module.bodyRenderer().validateTemplate(Values.text(values, "template", MailLayout.DEFAULT_TEMPLATE));
    }

    @Override
    public ActionResult run(AdminCaller caller, String action, String id, Map<String, String> input) {
        try {
            MailLayout layout = MailLayout.from(records.require(id));
            MailIdentity identity = identityFor(layout, Values.text(input, "identity"));
            String username = caller.username();
            var values = module.signatures().values(identity, username, SAMPLE_REFERENCE);
            values.putIfAbsent("identity.name", "Support");
            values.putIfAbsent("user.name", "Support team");
            var signature = identity == null ? "**Support team**"
                    : module.signatures().resolve(identity, layout.workspace(), username, "auto", SAMPLE_REFERENCE).template();
            boolean preview = "preview".equals(action);
            var renderer = module.bodyRenderer();
            var body = renderer.render(layout, SAMPLE_MESSAGE, renderer.signature(signature, values), values, preview);
            if (preview) return new ActionResult(true, null, null, null, List.of(), body.html());

            if (identity == null) throw new IllegalArgumentException("Add a sending identity in this workspace first");
            SmtpProfile profile = SmtpProfile.from(module.profiles().require(identity.profileId()));
            var logo = body.inlineLogoId() == null ? null : renderer.inlineLogo(layout.workspace(), body.inlineLogoId());
            return TestMailSender.send(module, profile, identity, input.get("to"), "Layout test · " + layout.name(),
                    body.text(), body.html(), logo);
        } catch (Exception e) {
            return ActionResult.failed(String.valueOf(e.getMessage()));
        }
    }

    private MailIdentity identityFor(MailLayout layout, String selected) {
        String key = selected == null ? layout.identity() : selected;
        if (key == null) {
            return module.identities().all().stream().map(MailIdentity::from)
                    .filter(identity -> Objects.equals(identity.workspaceId(), layout.workspace())).findFirst().orElse(null);
        }
        MailIdentity identity = MailIdentity.from(module.identities().require(key));
        checkIdentity(identity, layout.workspace());
        if (!layout.appliesTo(key)) throw new IllegalArgumentException("Use the layout’s assigned identity");
        return identity;
    }

    private static void checkIdentity(MailIdentity identity, long workspace) {
        if (!Objects.equals(identity.workspaceId(), workspace)) {
            throw new IllegalArgumentException("The identity needs to belong to the layout’s workspace");
        }
    }
}
