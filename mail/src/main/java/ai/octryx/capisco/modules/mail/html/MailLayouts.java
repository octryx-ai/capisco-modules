package ai.octryx.capisco.modules.mail.html;

import ai.octryx.capisco.modules.mail.config.MailIdentity;
import ai.octryx.capisco.modules.mail.store.ConfigRecords;

import java.util.Comparator;

public final class MailLayouts {

    private final ConfigRecords records;

    public MailLayouts(ConfigRecords records) {
        this.records = records;
    }

    public MailLayout resolve(MailIdentity identity, String choice) {
        long workspace = identity.workspaceId();
        if ("none".equalsIgnoreCase(choice)) return MailLayout.builtin(workspace, false);
        var candidates = records.all().stream().map(MailLayout::from)
                .filter(layout -> layout.workspace() == workspace && layout.appliesTo(identity.id()))
                .sorted(Comparator.comparing((MailLayout layout) -> layout.identity() == null)
                        .thenComparing(MailLayout::name, String.CASE_INSENSITIVE_ORDER).thenComparing(MailLayout::id))
                .toList();
        if (choice == null || choice.isBlank() || "auto".equalsIgnoreCase(choice)) {
            return candidates.isEmpty() ? MailLayout.builtin(workspace, true) : candidates.getFirst();
        }
        return candidates.stream().filter(layout -> layout.id().equals(choice) || layout.name().equalsIgnoreCase(choice))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("The layout is unavailable for this identity"));
    }
}
