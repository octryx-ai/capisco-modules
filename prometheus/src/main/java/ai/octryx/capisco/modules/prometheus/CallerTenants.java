package ai.octryx.capisco.modules.prometheus;

import ai.octryx.capisco.moduleapi.connector.ConnectorException;

import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Which tenants a call may read, and the query that keeps it there. Fails closed: a caller the scope cannot place,
 * or one without a usable tenant key, gets nothing.
 */
final class CallerTenants {

    static final Pattern TENANT_KEY = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private CallerTenants() {}

    /** The caller's visible tenant keys; null = unrestricted (every tenant). Refuses a caller without tenants. */
    static Set<String> of(PrometheusConnector.Scope scope) {
        Optional<Set<String>> keys;
        try {
            keys = scope == null ? null : scope.visibleTenantKeys();
        } catch (RuntimeException e) {
            throw noTenant(); // cannot tell who is asking: nothing (fail closed)
        }
        if (keys == null) throw noTenant();
        if (keys.isEmpty()) return null;
        var safe = new TreeSet<String>();
        for (String k : keys.get()) if (k != null && TENANT_KEY.matcher(k).matches()) safe.add(k);
        if (safe.isEmpty()) throw noTenant();
        return safe;
    }

    /** The tenant parameter narrows what the caller sees; it never widens it. null = no filter (unrestricted, unnarrowed). */
    static Set<String> narrow(Set<String> visible, String requested) {
        if (requested == null || requested.isBlank() || requested.equalsIgnoreCase("all") || requested.equals("*")) return visible;
        var wanted = new TreeSet<String>();
        for (String part : requested.split(",")) {
            String k = part.trim();
            if (k.isEmpty()) continue;
            if (!TENANT_KEY.matcher(k).matches()) throw new ConnectorException(ConnectorException.BAD_REQUEST, "invalidParams", "Invalid tenant");
            wanted.add(k);
        }
        if (wanted.isEmpty()) return visible;
        if (visible == null) return wanted;
        wanted.retainAll(visible);
        if (wanted.isEmpty()) throw new ConnectorException(ConnectorException.FORBIDDEN, "denied", "Tenant not visible");
        return wanted;
    }

    /** The query with the tenant matcher in every selector; refused when that cannot be done with certainty. */
    static String restrict(String query, String matcher) {
        try {
            return PromqlTenantRewriter.rewrite(query, matcher);
        } catch (PromqlTenantRewriter.Refused e) {
            throw new ConnectorException(ConnectorException.FORBIDDEN, "notTenantSafe",
                    "The query cannot be limited to your tenants: " + e.getMessage());
        }
    }

    static ConnectorException noTenant() {
        return new ConnectorException(ConnectorException.FORBIDDEN, "noTenant", "No tenant assigned - no metrics are visible");
    }
}
