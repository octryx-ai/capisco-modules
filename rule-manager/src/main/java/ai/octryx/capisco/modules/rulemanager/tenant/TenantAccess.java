package ai.octryx.capisco.modules.rulemanager.tenant;

import ai.octryx.capisco.moduleapi.ModuleTenantKeyKind;
import ai.octryx.capisco.moduleapi.ModuleTenantScope;
import ai.octryx.capisco.moduleapi.TenantDirectory;
import ai.octryx.capisco.moduleapi.TenantInfo;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Native Capisco tenant scoping and identity resolution.
 *
 * <p>Uses {@link ModuleTenantKeyKind#PLATFORM_ID} directly: every tenant-owned row carries
 * the tenant's canonical string key ({@link TenantInfo#getExternalKey()}, falling back to
 * {@link TenantInfo#getId()} when an installation does not assign external keys). Fails closed
 * whenever the caller's tenant scope is empty.
 */
@Component
public class TenantAccess {

    private final ModuleTenantScope scope;
    private final TenantDirectory directory;

    public TenantAccess(ModuleTenantScope scope, TenantDirectory directory) {
        this.scope = scope;
        this.directory = directory;
    }

    public record TenantView(long id, String key, String name, Long parentId) {}

    /** Canonical tenant key used in all tenant-owned tables of this module. */
    public static String keyOf(TenantInfo tenant) {
        if (tenant == null) {
            return null;
        }
        String ext = tenant.getExternalKey();
        if (ext != null && !ext.isBlank()) {
            return ext.trim();
        }
        return tenant.getId() != null ? String.valueOf(tenant.getId()) : null;
    }

    public boolean unrestricted() {
        return scope.unrestricted();
    }

    /**
     * Visible tenant keys for the signed-in caller. Empty {@link Optional} means unrestricted;
     * a present empty set means the caller may see nothing.
     */
    public Optional<Set<String>> visibleKeys() {
        Optional<Set<String>> raw = scope.visibleTenantKeys(ModuleTenantKeyKind.PLATFORM_ID);
        if (raw.isEmpty()) {
            return Optional.empty();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String key : raw.get()) {
            if (key != null && !key.isBlank()) {
                normalized.add(key.trim());
            }
        }
        return Optional.of(normalized);
    }

    /** Appends a parameterized tenant filter to a WHERE clause (fails closed on empty scope). */
    public String andFilter(String column, MapSqlParameterSource params, String paramName) {
        Optional<Set<String>> visible = visibleKeys();
        if (visible.isEmpty()) {
            return "";
        }
        if (visible.get().isEmpty()) {
            return " AND 1 = 0";
        }
        params.addValue(paramName, visible.get());
        return " AND " + column + " IN (:" + paramName + ")";
    }

    /** Appends a parameterized filter allowing global rows ({@code column IS NULL}) plus visible tenants. */
    public String andFilterOrGlobal(String column, MapSqlParameterSource params, String paramName) {
        Optional<Set<String>> visible = visibleKeys();
        if (visible.isEmpty()) {
            return "";
        }
        if (visible.get().isEmpty()) {
            return " AND " + column + " IS NULL";
        }
        params.addValue(paramName, visible.get());
        return " AND (" + column + " IS NULL OR " + column + " IN (:" + paramName + "))";
    }

    public boolean maySee(String tenantKey) {
        Optional<Set<String>> visible = visibleKeys();
        if (visible.isEmpty()) {
            return true;
        }
        return tenantKey != null && !tenantKey.isBlank() && visible.get().contains(tenantKey.trim());
    }

    public void requireVisible(String tenantKey) {
        if (!maySee(tenantKey)) {
            throw new AccessDeniedException("The requested tenant is outside your scope.");
        }
    }

    /** Resolves a tenant key from user input, verifying the caller may access it. */
    public String resolveWritableTenant(String requestedTenantKey) {
        if (requestedTenantKey != null && !requestedTenantKey.isBlank()) {
            String trimmed = requestedTenantKey.trim();
            // Allow matching by canonical key or numeric row id in TenantDirectory
            String canonical = findByKeyOrId(trimmed).map(TenantAccess::keyOf).orElse(trimmed);
            requireVisible(canonical);
            return canonical;
        }
        List<TenantView> visible = visibleTenants();
        if (visible.size() == 1) {
            return visible.get(0).key();
        }
        throw new IllegalArgumentException("Specify tenantId for this resource.");
    }

    public Optional<TenantInfo> findByKeyOrId(String keyOrId) {
        if (keyOrId == null || keyOrId.isBlank()) {
            return Optional.empty();
        }
        String needle = keyOrId.trim();
        for (TenantInfo t : directory.findAllTenants()) {
            String key = keyOf(t);
            if (needle.equals(key) || (t.getId() != null && needle.equals(String.valueOf(t.getId())))) {
                return Optional.of(t);
            }
        }
        return Optional.empty();
    }

    public String displayName(String tenantKey) {
        if (tenantKey == null || tenantKey.isBlank()) {
            return "Global";
        }
        return findByKeyOrId(tenantKey).map(TenantInfo::getName).orElse(tenantKey);
    }

    public List<TenantView> visibleTenants() {
        Optional<Set<String>> visible = visibleKeys();
        List<TenantView> out = new ArrayList<>();
        for (TenantInfo t : directory.findAllTenants()) {
            String key = keyOf(t);
            if (key == null) {
                continue;
            }
            if (visible.isEmpty() || visible.get().contains(key)) {
                out.add(new TenantView(
                        t.getId() == null ? 0L : t.getId(),
                        key,
                        t.getName() == null ? key : t.getName(),
                        t.getParentId()));
            }
        }
        return out;
    }

    public String currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getName() != null && !auth.getName().isBlank()) {
            return auth.getName();
        }
        return "system";
    }
}
