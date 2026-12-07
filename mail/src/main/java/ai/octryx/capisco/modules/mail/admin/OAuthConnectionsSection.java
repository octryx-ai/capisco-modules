package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.admin.ActionResult;
import ai.octryx.capisco.moduleapi.admin.AdminAction;
import ai.octryx.capisco.moduleapi.admin.AdminCaller;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.oauth.OAuthFlow;
import ai.octryx.capisco.modules.mail.oauth.OAuthTokens;
import ai.octryx.capisco.modules.mail.store.Diagnostics;
import ai.octryx.capisco.modules.mail.store.Values;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OAuth connections for Microsoft 365, Google or a custom authorisation server. Connect starts the consent in the
 * browser, the return page finishes it, Disconnect revokes where the provider allows and forgets the tokens.
 */
final class OAuthConnectionsSection extends RecordSection {

    OAuthConnectionsSection(MailModule module) {
        super(module, module.oauthConnections());
    }

    @Override public String id() { return OAuthFlow.SECTION; }

    @Override public String label() { return "mail.section.oauth"; }

    @Override public String description() { return "mail.section.oauth.description"; }

    @Override
    public List<SettingField> fields() {
        return List.of(SettingField.text("name", "mail.field.name", true),
                SettingField.select("provider", "mail.field.provider", List.of("microsoft", "google", "custom"), "microsoft"),
                SettingField.text("clientId", "mail.field.clientId", true),
                new SettingField("clientSecret", "mail.field.clientSecret", SettingField.Type.SECRET, false, List.of(),
                        null, null),
                new SettingField("tenant", "mail.field.tenant", SettingField.Type.TEXT, false, List.of(), "organizations",
                        "mail.field.tenant.help"),
                SettingField.text("mailbox", "mail.field.mailbox", false),
                SettingField.text("authorizeUrl", "mail.field.authorizeUrl", false),
                SettingField.text("tokenUrl", "mail.field.tokenUrl", false),
                SettingField.text("revokeUrl", "mail.field.revokeUrl", false),
                SettingField.text("scopes", "mail.field.scopes", false));
    }

    @Override
    public List<AdminColumn> columns() {
        return List.of(new AdminColumn("name", "mail.field.name"), new AdminColumn("provider", "mail.field.provider"),
                new AdminColumn("mailbox", "mail.field.mailbox"), new AdminColumn("status", "mail.column.status"));
    }

    @Override
    public List<AdminAction> actions() {
        return List.of(AdminAction.row("connect", "mail.action.connect"),
                new AdminAction("disconnect", "mail.action.disconnect", true, List.of(), "mail.action.disconnect.confirm"));
    }

    @Override
    Map<String, Object> cells(StoredRecord record) {
        var d = record.data();
        Map<String, Object> cells = new LinkedHashMap<>();
        cells.put("name", Values.text(d, "name"));
        cells.put("provider", Values.text(d, "provider"));
        cells.put("mailbox", Values.text(d, "mailbox", ""));
        String status = Values.text(d, "_status", "not connected");
        String by = Values.text(d, "_connectedBy");
        cells.put("status", status + (OAuthTokens.CONNECTED.equals(status) && by != null ? " by " + by : "")
                + (Values.text(d, "_error") != null && !OAuthTokens.CONNECTED.equals(status) ? " - " + Values.text(d, "_error") : ""));
        return cells;
    }

    @Override
    List<String> rowActions(StoredRecord record) {
        boolean connected = OAuthTokens.CONNECTED.equals(Values.text(record.data(), "_status"));
        return connected ? List.of("connect", "disconnect") : List.of("connect");
    }

    @Override
    void validate(String id, Map<String, String> values) {
        if ("custom".equals(values.get("provider")) && (values.get("authorizeUrl") == null || values.get("tokenUrl") == null)) {
            throw new IllegalArgumentException("A custom connection needs its authorisation and token URLs");
        }
    }

    @Override
    public ActionResult run(AdminCaller caller, String action, String id, Map<String, String> input) {
        try {
            return switch (action) {
                case "connect" -> ActionResult.redirect(module.oauth().start(caller, id));
                case "disconnect" -> {
                    boolean revoked = module.oauth().disconnect(id);
                    module.diagnostics().record(Diagnostics.Kind.OAUTH, null, null, id, "disconnected",
                            revoked ? "revoked at the provider" : "tokens forgotten");
                    yield ActionResult.done(revoked ? "Revoked and disconnected" : "Disconnected (tokens forgotten)");
                }
                case AdminAction.RETURN -> {
                    String connection = module.oauth().complete(caller, input);
                    module.diagnostics().record(Diagnostics.Kind.OAUTH, null, null, connection, "connected",
                            "by " + caller.username());
                    yield ActionResult.done("Connected");
                }
                default -> ActionResult.failed("Unknown action");
            };
        } catch (RuntimeException e) {
            module.diagnostics().record(Diagnostics.Kind.OAUTH, null, null, id, action + " failed", e.getMessage());
            return ActionResult.failed(String.valueOf(e.getMessage()));
        }
    }
}
