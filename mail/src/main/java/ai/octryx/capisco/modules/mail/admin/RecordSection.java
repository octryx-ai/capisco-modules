package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.admin.AdminCaller;
import ai.octryx.capisco.moduleapi.admin.AdminSection;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.store.ConfigRecords;

import java.util.List;
import java.util.Map;

/** A mail settings screen over one collection of configuration records, for administrators. */
abstract class RecordSection implements AdminSection {

    static final String GROUP = "mail.group";

    protected final MailModule module;
    protected final ConfigRecords records;

    RecordSection(MailModule module, ConfigRecords records) {
        this.module = module;
        this.records = records;
    }

    @Override
    public String group() {
        return GROUP;
    }

    /** The list cells of a record. */
    abstract Map<String, Object> cells(StoredRecord record);

    /** Checks values beyond the field types; throws {@link IllegalArgumentException} with the reason. */
    void validate(String id, Map<String, String> values) {
    }

    /** Row actions offered for a record. */
    List<String> rowActions(StoredRecord record) {
        return actions().stream().filter(a -> a.row()).map(a -> a.id()).toList();
    }

    @Override
    public List<AdminRow> rows(AdminCaller caller) {
        return records.all().stream().map(r -> new AdminRow(r.key(), cells(r), ConfigRecords.values(r), rowActions(r)))
                .toList();
    }

    @Override
    public String save(AdminCaller caller, String id, Map<String, String> values) {
        if (id != null) records.require(id);
        validate(id, values);
        return records.save(id, values, null);
    }

    @Override
    public void delete(AdminCaller caller, String id) {
        records.require(id);
        records.delete(id);
    }
}
