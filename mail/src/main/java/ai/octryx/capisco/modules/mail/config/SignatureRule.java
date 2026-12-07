package ai.octryx.capisco.modules.mail.config;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.modules.mail.store.Values;

/**
 * A signature an administrator keeps: the default of a workspace or the rule of one team in it. On a workspace
 * default, {@code lockPersonal} stops personal signatures in that workspace.
 */
public record SignatureRule(String id, String name, String scope, Long workspaceId, String team, String text,
                            boolean lockPersonal) {

    public static final String WORKSPACE = "workspace";
    public static final String TEAM = "team";

    public static SignatureRule from(StoredRecord record) {
        var v = record.data();
        return new SignatureRule(record.key(), Values.text(v, "name", record.key()), Values.text(v, "scope", WORKSPACE),
                Values.optionalLong(v, "workspaceId"), Values.text(v, "team"), Values.text(v, "text", ""),
                Values.flag(v, "lockPersonal", false));
    }
}
