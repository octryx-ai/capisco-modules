package ai.octryx.capisco.modules.mail.admin;

import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.modules.mail.store.ConfigRecords;
import ai.octryx.capisco.modules.mail.store.Values;

import java.util.List;
import java.util.Optional;

/** Names instead of ids on the admin screens: record choices as labelled options, workspaces by their name. */
public final class DisplayNames {

    private DisplayNames() {
    }

    /** The records of a collection as select options that store the key and show the name. */
    public static List<String> options(ConfigRecords records) {
        return records.all().stream().map(r -> SettingField.option(r.key(), Values.text(r.data(), "name", r.key()))).toList();
    }

    /** The name of a record for a cell; the key when the record is gone. */
    public static String recordName(ConfigRecords records, String key) {
        if (key == null || key.isBlank()) return "";
        return records.find(key).map(r -> Values.text(r.data(), "name", key)).orElse(key);
    }

    /** The name of a workspace for a cell; the number when the host does not know it. */
    public static String workspace(MessagingHost host, Long id) {
        if (id == null) return "";
        Optional<String> name = host.workspaceName(id);
        return name.orElse(String.valueOf(id));
    }

    /** A stored instant as "2026-12-07 10:20" (UTC), for lists; anything else as it is. */
    static String time(String instant) {
        if (instant == null) return "";
        try {
            return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(java.time.ZoneOffset.UTC)
                    .format(java.time.Instant.parse(instant));
        } catch (java.time.format.DateTimeParseException e) {
            return instant;
        }
    }
}
