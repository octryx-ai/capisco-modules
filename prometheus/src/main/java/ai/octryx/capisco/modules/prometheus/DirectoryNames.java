package ai.octryx.capisco.modules.prometheus;

import ai.octryx.capisco.moduleapi.TenantDirectory;
import ai.octryx.capisco.moduleapi.TenantInfo;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Tenant key -> name from the host's tenant directory, read at most once a minute (a small table). */
final class DirectoryNames implements Function<String, String> {
    private final TenantDirectory directory;
    private volatile Map<String, String> names = Map.of();
    private volatile long loadedAt;

    DirectoryNames(TenantDirectory directory) {
        this.directory = directory;
    }

    @Override
    public String apply(String key) {
        long now = System.currentTimeMillis();
        if (now - loadedAt > 60_000) {
            try {
                var byKey = new HashMap<String, String>();
                var dup = new HashSet<String>();
                for (TenantInfo t : directory == null ? List.<TenantInfo>of() : directory.findAllTenants()) {
                    String k = t.getExternalKey();
                    if (k == null || k.isBlank()) continue;
                    if (byKey.putIfAbsent(k.trim(), t.getName()) != null) dup.add(k.trim());
                }
                dup.forEach(byKey::remove); // two tenants under one key: show the key, not a guess
                names = Map.copyOf(byKey);
            } catch (RuntimeException e) {
                // the directory cannot be read: show keys, never fail the page for a name
            }
            loadedAt = now;
        }
        return names.get(key);
    }
}
