package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.admin.ActionResult;
import ai.octryx.capisco.moduleapi.admin.AdminAction;
import ai.octryx.capisco.moduleapi.admin.AdminCaller;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.config.MailIdentity;
import ai.octryx.capisco.modules.mail.config.SmtpProfile;
import ai.octryx.capisco.modules.mail.store.Diagnostics;

import java.util.*;

/**
 * SMTP profiles: servers mail leaves through, with TLS mode and login, or the local test transport. Buttons test
 * the connection and send a test mail through an identity that uses the profile.
 */
final class SmtpProfilesSection extends RecordSection {

    SmtpProfilesSection(MailModule module) {
        super(module, module.profiles());
    }

    @Override public String id() { return "mail.smtp-profiles"; }

    @Override public String label() { return "mail.section.smtpProfiles"; }

    @Override public String description() { return "mail.section.smtpProfiles.description"; }

    @Override
    public List<SettingField> fields() {
        return List.of(SettingField.text("name", "mail.field.name", true),
                SettingField.select("transport", "mail.field.transport", List.of("smtp", "test"), "smtp"),
                SettingField.text("host", "mail.field.host", false),
                new SettingField("port", "mail.field.port", SettingField.Type.NUMBER, false, List.of(), "587", null),
                SettingField.select("security", "mail.field.security", List.of("starttls", "tls", "none"), "starttls"),
                SettingField.text("username", "mail.field.username", false),
                SettingField.select("auth", "mail.field.auth", List.of("password", "oauth", "none"), "password"),
                new SettingField("password", "mail.field.password", SettingField.Type.SECRET, false, List.of(), null, null),
                new SettingField("oauthConnection", "mail.field.oauthConnection", SettingField.Type.SELECT, false,
                        DisplayNames.options(module.oauthConnections()), null, null));
    }

    @Override
    public List<AdminColumn> columns() {
        return List.of(new AdminColumn("name", "mail.field.name"), new AdminColumn("transport", "mail.field.transport"),
                new AdminColumn("server", "mail.column.server"), new AdminColumn("login", "mail.column.login"));
    }

    @Override
    public List<AdminAction> actions() {
        return List.of(AdminAction.row("test-connection", "mail.action.testConnection"),
                new AdminAction("test-send", "mail.action.testSend", true,
                        List.of(SettingField.text("to", "mail.field.testRecipient", true)), null));
    }

    @Override
    Map<String, Object> cells(StoredRecord record) {
        SmtpProfile p = SmtpProfile.from(record);
        Map<String, Object> cells = new LinkedHashMap<>();
        cells.put("name", p.name());
        cells.put("transport", p.transport());
        cells.put("server", p.testTransport() ? "-" : p.host() + ":" + p.port() + " (" + p.security() + ")");
        cells.put("login", p.testTransport() ? "-" : p.auth() + (p.username() == null ? "" : " " + p.username()));
        return cells;
    }

    @Override
    void validate(String id, Map<String, String> values) {
        if (!"test".equals(values.get("transport")) && (values.get("host") == null || values.get("host").isBlank())) {
            throw new IllegalArgumentException("An SMTP profile needs a host");
        }
        if ("none".equals(values.get("security")) && !module.settings().plainAllowed(values.get("host"))) {
            throw new IllegalArgumentException("Without TLS only for hosts in app.messaging.mail.plain-hosts");
        }
        if ("oauth".equals(values.get("auth"))) module.oauthConnections().require(values.get("oauthConnection"));
    }

    @Override
    public ActionResult run(AdminCaller caller, String action, String id, Map<String, String> input) {
        SmtpProfile profile = SmtpProfile.from(records.require(id));
        try {
            if (action.equals("test-connection")) {
                if (profile.testTransport()) return ActionResult.done("The test transport needs no connection");
                module.smtp().check(profile.server());
                module.diagnostics().record(Diagnostics.Kind.SEND, null, null, profile.name(), "connection ok", null);
                return ActionResult.done("Connected and logged in to " + profile.host());
            }
            return testSend(profile, input.get("to"));
        } catch (Exception e) {
            module.diagnostics().record(Diagnostics.Kind.SEND, null, null, profile.name(), "test failed", e.getMessage());
            return ActionResult.failed(String.valueOf(e.getMessage()));
        }
    }

    private ActionResult testSend(SmtpProfile profile, String to) throws Exception {
        MailIdentity identity = module.identities().all().stream().map(MailIdentity::from)
                .filter(i -> profile.id().equals(i.profileId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No identity uses this profile yet"));
        return TestMailSender.send(module, profile, identity, to, "Test mail",
                "This is a test mail of the SMTP profile " + profile.name() + ".", null, null);
    }
}
