package ai.octryx.capisco.modules.tempo;

import ai.octryx.capisco.moduleapi.connector.ConnectorException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Which tenants a read may see and how Tempo is told: a resource attribute condition in every TraceQL query plus a
 * check of every span of a fetched trace (mode {@code attribute}), or the {@code X-Scope-OrgID} header (mode
 * {@code org-id}). Fails closed.
 */
final class TempoTenants {

    static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
    static final Pattern ATTRIBUTE = Pattern.compile("[A-Za-z_][A-Za-z0-9_.]{0,99}");

    enum Mode { ATTRIBUTE, ORG_ID }

    private final Mode mode;
    private final String attribute;
    private final List<String> adminOrgIds;
    private final Supplier<Optional<Set<String>>> scope;

    TempoTenants(Mode mode, String attribute, List<String> adminOrgIds, Supplier<Optional<Set<String>>> scope) {
        if (mode == Mode.ATTRIBUTE && (attribute == null || !ATTRIBUTE.matcher(attribute).matches())) {
            throw new IllegalStateException("app.connectors.tempo.tenant-attribute: invalid attribute name");
        }
        this.mode = mode;
        this.attribute = attribute;
        this.adminOrgIds = adminOrgIds == null ? List.of() : adminOrgIds.stream().filter(k -> KEY.matcher(k).matches()).toList();
        this.scope = scope;
    }

    /** The resource attribute that names the tenant (without the {@code resource.} prefix). */
    String attribute() {
        return attribute;
    }

    /** One read's tenants: null = every tenant. */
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

    /** The TraceQL condition every query gets, or null when none is needed. */
    String condition(Set<String> visible) {
        if (mode != Mode.ATTRIBUTE || visible == null) return null;
        String field = "resource." + attribute;
        return visible.size() == 1 ? field + " = " + TraceQl.quote(visible.iterator().next())
                : field + " =~ " + TraceQl.quote(TraceQl.anyOf(visible));
    }

    Map<String, String> headers(Set<String> visible) {
        if (mode != Mode.ORG_ID) return Map.of();
        Set<String> orgs = visible != null ? visible : new TreeSet<>(adminOrgIds);
        if (orgs.isEmpty()) {
            throw new ConnectorException(ConnectorException.FORBIDDEN, "noTenant",
                    "Readers of every tenant need app.connectors.tempo.org-ids in org-id mode");
        }
        return Map.of("X-Scope-OrgID", String.join("|", orgs));
    }

    /** In attribute mode a span belongs to a visible tenant only when its resource names one. */
    boolean allows(String tenant, Set<String> visible) {
        return mode != Mode.ATTRIBUTE || visible == null || (tenant != null && visible.contains(tenant));
    }

    static ConnectorException noTenant() {
        return new ConnectorException(ConnectorException.FORBIDDEN, "noTenant", "No tenant assigned - no traces are visible");
    }
}
