package ai.octryx.capisco.modules.loki;

import ai.octryx.capisco.moduleapi.connector.ConnectorException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Which tenants a read may see and how Loki is told: a label matcher in every stream selector (mode {@code label}) or
 * the {@code X-Scope-OrgID} header with the tenants as org ids (mode {@code org-id}). Fails closed.
 */
final class LokiTenants {

    static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

    enum Mode { LABEL, ORG_ID }

    private final Mode mode;
    private final String label;
    private final List<String> adminOrgIds;
    private final Supplier<Optional<Set<String>>> scope;

    LokiTenants(Mode mode, String label, List<String> adminOrgIds, Supplier<Optional<Set<String>>> scope) {
        if (mode == Mode.LABEL && (label == null || !LogQl.LABEL.matcher(label).matches())) {
            throw new IllegalStateException("app.connectors.loki.tenant-label: invalid label name");
        }
        this.mode = mode;
        this.label = label;
        this.adminOrgIds = adminOrgIds == null ? List.of() : adminOrgIds.stream().filter(k -> KEY.matcher(k).matches()).toList();
        this.scope = scope;
    }

    String label() {
        return label;
    }

    /** One read's tenants: null = every tenant (an unrestricted caller in label mode). */
    Set<String> visible() {
        Optional<Set<String>> keys;
        try {
            keys = scope.get();
        } catch (RuntimeException e) {
            throw noTenant();
        }
        if (keys == null) throw noTenant();
        if (keys.isEmpty()) return null;
        var safe = new TreeSet<String>();
        for (String k : keys.get()) if (k != null && KEY.matcher(k).matches()) safe.add(k);
        if (safe.isEmpty()) throw noTenant();
        return safe;
    }

    /** The matcher every selector gets, or null when none is needed. */
    String matcher(Set<String> visible) {
        if (mode != Mode.LABEL || visible == null) return null;
        return visible.size() == 1 ? label + "=" + LogQl.quote(visible.iterator().next())
                : label + "=~" + LogQl.quote(LogQl.anyOf(visible));
    }

    /** The headers of a read: the org ids in org-id mode, nothing in label mode. */
    Map<String, String> headers(Set<String> visible) {
        if (mode != Mode.ORG_ID) return Map.of();
        Set<String> orgs = visible != null ? visible : new TreeSet<>(adminOrgIds);
        if (orgs.isEmpty()) {
            throw new ConnectorException(ConnectorException.FORBIDDEN, "noTenant",
                    "Readers of every tenant need app.connectors.loki.org-ids in org-id mode");
        }
        return Map.of("X-Scope-OrgID", String.join("|", orgs));
    }

    /** In label mode a stream must carry one of the visible tenants; anything else is dropped. */
    boolean allows(Map<String, String> streamLabels, Set<String> visible) {
        return mode != Mode.LABEL || visible == null || visible.contains(streamLabels.get(label));
    }

    static ConnectorException noTenant() {
        return new ConnectorException(ConnectorException.FORBIDDEN, "noTenant", "No tenant assigned - no logs are visible");
    }
}
