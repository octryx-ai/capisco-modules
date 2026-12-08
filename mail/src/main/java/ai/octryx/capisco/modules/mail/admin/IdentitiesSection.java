package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.config.MailIdentity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sender identities of a workspace (optionally one team): From, Reply-To, the SMTP profile, the domains the
 * addresses may use, and whether answers carry the conversation reference in the subject.
 */
final class IdentitiesSection extends RecordSection {

    IdentitiesSection(MailModule module) {
        super(module, module.identities());
    }

    @Override public String id() { return "mail.identities"; }

    @Override public String label() { return "mail.section.identities"; }

    @Override public String description() { return "mail.section.identities.description"; }

    @Override
    public List<SettingField> fields() {
        List<String> profiles = DisplayNames.options(module.profiles());
        return List.of(SettingField.text("name", "mail.field.name", true),
                SettingField.workspace("workspaceId", "mail.field.workspaceId", true),
                new SettingField("team", "mail.field.team", SettingField.Type.TEXT, false, List.of(), null,
                        "mail.field.team.help"),
                SettingField.text("fromAddress", "mail.field.fromAddress", true),
                SettingField.text("fromName", "mail.field.fromName", false),
                SettingField.text("replyTo", "mail.field.replyTo", false),
                new SettingField("profile", "mail.field.profile", SettingField.Type.SELECT, true, profiles, null, null),
                new SettingField("allowedDomains", "mail.field.allowedDomains", SettingField.Type.TEXT, false,
                        List.of(), null, "mail.field.allowedDomains.help"),
                new SettingField("subjectReference", "mail.field.subjectReference", SettingField.Type.BOOLEAN, false,
                        List.of(), "true", "mail.field.subjectReference.help"));
    }

    @Override
    public List<AdminColumn> columns() {
        return List.of(new AdminColumn("name", "mail.field.name"), new AdminColumn("from", "mail.field.fromAddress"),
                new AdminColumn("workspace", "mail.field.workspaceId"), new AdminColumn("profile", "mail.field.profile"),
                new AdminColumn("subjectReference", "mail.field.subjectReference"));
    }

    @Override
    Map<String, Object> cells(StoredRecord record) {
        MailIdentity i = MailIdentity.from(record);
        Map<String, Object> cells = new LinkedHashMap<>();
        cells.put("name", i.name());
        cells.put("from", (i.fromName() == null ? "" : i.fromName() + " ") + "<" + i.fromAddress() + ">");
        cells.put("workspace", DisplayNames.workspace(module.host(), i.workspaceId()) + (i.team() == null ? "" : " / " + i.team()));
        cells.put("profile", DisplayNames.recordName(module.profiles(), i.profileId()));
        cells.put("subjectReference", i.subjectReference() ? "on" : "off");
        return cells;
    }

    @Override
    void validate(String id, Map<String, String> values) {
        String from = values.get("fromAddress");
        if (from == null || !from.matches("[^@\\s<>,;]+@[^@\\s<>,;]+\\.[^@\\s<>,;]+")) {
            throw new IllegalArgumentException("The From address is not an address");
        }
        String replyTo = values.get("replyTo");
        if (replyTo != null && !replyTo.matches("[^@\\s<>,;]+@[^@\\s<>,;]+\\.[^@\\s<>,;]+")) {
            throw new IllegalArgumentException("The Reply-To address is not an address");
        }
        String name = values.get("fromName");
        if (name != null && name.matches(".*[\\r\\n<>\"].*")) throw new IllegalArgumentException("Invalid sender name");
        module.profiles().require(values.get("profile"));
        Map<String, Object> asData = new LinkedHashMap<>(values);
        MailIdentity probe = MailIdentity.from(new StoredRecord("x", "x", null, null, asData, 0, null, null));
        if (!probe.domainAllowed(probe.fromAddress()) || !probe.domainAllowed(probe.replyTo())) {
            throw new IllegalArgumentException("From and Reply-To must use one of the allowed domains");
        }
    }
}
