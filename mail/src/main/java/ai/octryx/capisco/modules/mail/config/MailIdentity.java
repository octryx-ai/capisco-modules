package ai.octryx.capisco.modules.mail.config;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.modules.mail.store.Values;

import java.util.List;
import java.util.Locale;

/**
 * A sender a workspace (optionally one team) may use: From, Reply-To, the SMTP profile, the domains its addresses
 * may use, and whether the conversation reference goes into the subject (on by default).
 */
public record MailIdentity(String id, String name, Long workspaceId, String team, String fromAddress,
                           String fromName, String replyTo, String profileId, List<String> allowedDomains,
                           boolean subjectReference, boolean workspaceDefault) {

    public static MailIdentity from(StoredRecord record) {
        var v = record.data();
        return new MailIdentity(record.key(), Values.text(v, "name", record.key()), Values.optionalLong(v, "workspaceId"),
                Values.text(v, "team"), lower(Values.text(v, "fromAddress")), Values.text(v, "fromName"),
                lower(Values.text(v, "replyTo")), Values.text(v, "profile"), Values.lowerList(v, "allowedDomains"),
                Values.flag(v, "subjectReference", true), Values.flag(v, "workspaceDefault", false));
    }

    /** True when the address's domain is one of the allowed domains (or no list is set). */
    public boolean domainAllowed(String address) {
        if (address == null) return true;
        if (allowedDomains.isEmpty()) return true;
        int at = address.lastIndexOf('@');
        return at > 0 && allowedDomains.contains(address.substring(at + 1).toLowerCase(Locale.ROOT));
    }

    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }
}
