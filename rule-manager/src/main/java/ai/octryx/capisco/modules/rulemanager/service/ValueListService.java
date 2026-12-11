package ai.octryx.capisco.modules.rulemanager.service;

import ai.octryx.capisco.moduleapi.ManagedLists;
import ai.octryx.capisco.moduleapi.ReferenceLists;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalCodec;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule;
import ai.octryx.capisco.modules.rulemanager.engine.FuzzySearch;
import ai.octryx.capisco.modules.rulemanager.engine.ListPatternMatcher;
import ai.octryx.capisco.modules.rulemanager.engine.RuleEvaluator.ListSnapshot;
import ai.octryx.capisco.modules.rulemanager.store.RuleManagerSchema;
import ai.octryx.capisco.modules.rulemanager.tenant.TenantAccess;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Manages reusable tenant-scoped and global value lists with {@code EXACT},
 * {@code EXACT_IGNORE_CASE}, and {@code WILDCARD} match modes.
 */
@Service
public class ValueListService {

    private final RuleManagerSchema schema;
    private final TenantAccess tenants;
    private ReferenceLists referenceLists;
    private ManagedLists managedLists;

    public ValueListService(RuleManagerSchema schema, TenantAccess tenants) {
        this.schema = schema;
        this.tenants = tenants;
    }

    @Autowired(required = false)
    public void setReferenceLists(ReferenceLists referenceLists) {
        this.referenceLists = referenceLists;
    }

    @Autowired(required = false)
    public void setManagedLists(ManagedLists managedLists) {
        this.managedLists = managedLists;
    }

    public record EntryInput(String techValue, String label, String code, String color, String meaning) {
        public EntryInput(String techValue, String label, String code, String color) {
            this(techValue, label, code, color, null);
        }
    }

    public record CreateListRequest(
            String tenantId,
            String name,
            String description,
            String matchMode,
            Long referenceListId,
            Long managedListId,
            List<String> values,
            List<EntryInput> entries) {}

    public record ReplaceValuesRequest(
            String name,
            String description,
            String matchMode,
            List<String> values,
            List<EntryInput> entries) {}

    public List<Map<String, Object>> listVisible(String tenantFilter, String search) {
        var jdbc = schema.jdbc();
        var params = new MapSqlParameterSource();
        StringBuilder sql = new StringBuilder("""
                SELECT l.id, l.uuid, l.tenant_id, l.name, l.description, l.match_mode,
                       l.reference_list_id, l.managed_list_id,
                       l.created_by, l.created_at, l.updated_by, l.updated_at,
                       (SELECT count(*) FROM rm_value_list_entry e WHERE e.list_id = l.id) AS entry_count
                  FROM rm_value_list l
                 WHERE 1 = 1
                """);
        sql.append(tenants.andFilterOrGlobal("l.tenant_id", params, "visibleTenants"));
        if (tenantFilter != null && !tenantFilter.isBlank()) {
            sql.append(" AND (l.tenant_id = :tenantFilter OR l.tenant_id IS NULL)");
            params.addValue("tenantFilter", tenantFilter.trim());
        }
        if (search != null && !search.isBlank()) {
            sql.append(" AND (lower(l.name) LIKE :q OR lower(COALESCE(l.description, '')) LIKE :q)");
            params.addValue("q", "%" + search.trim().toLowerCase() + "%");
        }
        sql.append(" ORDER BY lower(l.name), l.id");

        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), params);
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            out.add(toListSummary(r));
        }
        return out;
    }

    /** Deep fuzzy search across visible value lists (list name, description, AND entries). */
    public List<Map<String, Object>> fuzzySearch(String tenantFilter, String query) {
        List<Map<String, Object>> all = listVisible(tenantFilter, null);
        if (query == null || query.isBlank()) {
            return all;
        }
        List<Map<String, Object>> hits = new ArrayList<>();
        for (Map<String, Object> summary : all) {
            long id = ((Number) summary.get("id")).longValue();
            List<FuzzySearch.Candidate> cands = new ArrayList<>();
            cands.add(new FuzzySearch.Candidate("name", String.valueOf(summary.get("name"))));
            if (summary.get("description") != null) {
                cands.add(new FuzzySearch.Candidate("description", String.valueOf(summary.get("description"))));
            }
            for (Map<String, Object> entry : entriesOf(id)) {
                if (entry.get("techValue") != null) {
                    cands.add(new FuzzySearch.Candidate("entry", String.valueOf(entry.get("techValue"))));
                }
                if (entry.get("label") != null && !entry.get("label").equals(entry.get("techValue"))) {
                    cands.add(new FuzzySearch.Candidate("entry", String.valueOf(entry.get("label"))));
                }
            }
            List<FuzzySearch.FieldMatch> matched = FuzzySearch.matchAllTokens(query, cands);
            if (!matched.isEmpty()) {
                int score = matched.stream().mapToInt(FuzzySearch.FieldMatch::score).sum() / matched.size();
                Map<String, Object> row = new LinkedHashMap<>(summary);
                row.put("score", score);
                row.put("matches", matched);
                hits.add(row);
            }
        }
        hits.sort((a, b) -> Integer.compare(((Number) b.get("score")).intValue(), ((Number) a.get("score")).intValue()));
        return hits;
    }

    public Map<String, Object> get(long listId) {
        Map<String, Object> row = loadAccessibleRow(listId);
        Map<String, Object> result = toListSummary(row);
        result.put("entries", readEntries(row));
        return result;
    }

    /** Returns every active rule and open draft rule that references this value list. */
    public Map<String, Object> usage(long listId) {
        loadAccessibleRow(listId);
        var params = new MapSqlParameterSource();
        String tenantClause = tenants.andFilter("rs.tenant_id", params, "visibleTenants");

        List<Map<String, Object>> activeRefs = new ArrayList<>();
        List<Map<String, Object>> pubRows = schema.jdbc().queryForList("""
                SELECT rs.id AS rule_set_id, rs.name AS rule_set_name, rs.tenant_id,
                       p.version_number, p.document_json
                  FROM rm_rule_set rs
                  JOIN rm_publication p ON p.id = rs.active_publication_id
                 WHERE rs.retired_at IS NULL
                """ + tenantClause, params);
        for (Map<String, Object> r : pubRows) {
            var doc = CanonicalCodec.readDocument((String) r.get("document_json"));
            for (var entry : doc.rules()) {
                if (ruleReferencesList(entry.rule(), listId)) {
                    Map<String, Object> ref = new LinkedHashMap<>();
                    ref.put("ruleSetId", ((Number) r.get("rule_set_id")).longValue());
                    ref.put("ruleSetName", r.get("rule_set_name"));
                    ref.put("versionNumber", r.get("version_number"));
                    ref.put("position", entry.position());
                    ref.put("ruleNumber", entry.rule().number());
                    ref.put("ruleName", entry.rule().name());
                    activeRefs.add(ref);
                }
            }
        }

        List<Map<String, Object>> draftRefs = new ArrayList<>();
        List<Map<String, Object>> draftRows = schema.jdbc().queryForList("""
                SELECT rs.id AS rule_set_id, rs.name AS rule_set_name, dr.position, dr.rule_number, dr.name, dr.canonical_json
                  FROM rm_rule_set rs
                  JOIN rm_draft d ON d.rule_set_id = rs.id
                  JOIN rm_draft_rule dr ON dr.draft_id = d.id
                 WHERE rs.retired_at IS NULL
                """ + tenantClause, params);
        for (Map<String, Object> r : draftRows) {
            if (ruleReferencesList(CanonicalCodec.readRule((String) r.get("canonical_json")), listId)) {
                Map<String, Object> ref = new LinkedHashMap<>();
                ref.put("ruleSetId", ((Number) r.get("rule_set_id")).longValue());
                ref.put("ruleSetName", r.get("rule_set_name"));
                ref.put("position", r.get("position"));
                ref.put("ruleNumber", r.get("rule_number"));
                ref.put("ruleName", r.get("name"));
                draftRefs.add(ref);
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("listId", listId);
        out.put("activeRuleCount", activeRefs.size());
        out.put("draftRuleCount", draftRefs.size());
        out.put("activeRules", activeRefs);
        out.put("draftRules", draftRefs);
        return out;
    }

    private static boolean ruleReferencesList(CanonicalRule rule, long listId) {
        for (var c : rule.conditions()) {
            if (valueReferencesList(c.value(), listId)) return true;
        }
        return false;
    }

    private static boolean valueReferencesList(CanonicalRule.Value v, long listId) {
        if (v instanceof CanonicalRule.ListRefValue lv) return lv.listId() == listId;
        if (v instanceof CanonicalRule.CompositeValue cv) {
            return cv.terms().stream().anyMatch(t -> valueReferencesList(t.value(), listId));
        }
        return false;
    }

    @Transactional
    public Map<String, Object> create(CreateListRequest req) {
        if (req == null || req.name() == null || req.name().isBlank()) {
            throw new IllegalArgumentException("List name is required.");
        }
        String name = req.name().trim();
        if (name.length() > 200) {
            throw new IllegalArgumentException("List name must be at most 200 characters.");
        }
        String mode = ListPatternMatcher.normalizeMode(req.matchMode());
        String tenantId = null;
        if (req.tenantId() != null && !req.tenantId().isBlank()) {
            tenantId = tenants.resolveWritableTenant(req.tenantId());
        } else if (!tenants.unrestricted()) {
            tenantId = tenants.resolveWritableTenant(null);
        }

        List<EntryInput> entries = normalizeEntries(req.entries(), req.values());
        ListPatternMatcher.validateForSave(mode, entries.stream().map(EntryInput::techValue).toList());

        var jdbc = schema.jdbc();
        String user = tenants.currentUser();
        Timestamp now = Timestamp.from(Instant.now());
        String uuid = UUID.randomUUID().toString();

        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update("""
                INSERT INTO rm_value_list
                    (uuid, tenant_id, name, description, match_mode, reference_list_id, managed_list_id,
                     created_by, created_at, updated_by, updated_at)
                VALUES
                    (:uuid, :tenantId, :name, :description, :matchMode, :refId, :managedId,
                     :user, :now, :user, :now)
                """,
                new MapSqlParameterSource()
                        .addValue("uuid", uuid)
                        .addValue("tenantId", tenantId)
                        .addValue("name", name)
                        .addValue("description", trimOrNull(req.description()))
                        .addValue("matchMode", mode)
                        .addValue("refId", req.referenceListId())
                        .addValue("managedId", req.managedListId())
                        .addValue("user", user)
                        .addValue("now", now),
                kh, new String[]{"id"});

        long listId = requireKey(kh);
        insertEntries(listId, entries);
        return get(listId);
    }

    @Transactional
    public Map<String, Object> replaceValues(long listId, ReplaceValuesRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("Update payload is required.");
        }
        Map<String, Object> existing = loadAccessibleRow(listId);
        String tenantId = (String) existing.get("tenant_id");
        if (tenantId != null) {
            tenants.requireVisible(tenantId);
        } else if (!tenants.unrestricted()) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "Only unrestricted administrators may edit global lists.");
        }

        String mode = req.matchMode() != null
                ? ListPatternMatcher.normalizeMode(req.matchMode())
                : ListPatternMatcher.normalizeMode((String) existing.get("match_mode"));
        String name = req.name() != null && !req.name().isBlank()
                ? req.name().trim() : (String) existing.get("name");
        String description = req.description() != null
                ? trimOrNull(req.description()) : (String) existing.get("description");

        List<EntryInput> entries = normalizeEntries(req.entries(), req.values());
        ListPatternMatcher.validateForSave(mode, entries.stream().map(EntryInput::techValue).toList());

        var jdbc = schema.jdbc();
        jdbc.update("""
                UPDATE rm_value_list
                   SET name = :name, description = :description, match_mode = :matchMode,
                       updated_by = :user, updated_at = :now
                 WHERE id = :id
                """,
                new MapSqlParameterSource()
                        .addValue("id", listId)
                        .addValue("name", name)
                        .addValue("description", description)
                        .addValue("matchMode", mode)
                        .addValue("user", tenants.currentUser())
                        .addValue("now", Timestamp.from(Instant.now())));

        jdbc.update("DELETE FROM rm_value_list_entry WHERE list_id = :id",
                new MapSqlParameterSource("id", listId));
        insertEntries(listId, entries);
        return get(listId);
    }

    @Transactional
    public void delete(long listId) {
        Map<String, Object> existing = loadAccessibleRow(listId);
        String tenantId = (String) existing.get("tenant_id");
        if (tenantId != null) {
            tenants.requireVisible(tenantId);
        } else if (!tenants.unrestricted()) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "Only unrestricted administrators may delete global lists.");
        }
        schema.jdbc().update("DELETE FROM rm_value_list WHERE id = :id",
                new MapSqlParameterSource("id", listId));
    }

    public ListPatternMatcher.TestResult testStoredList(long listId, String sample) {
        Map<String, Object> row = loadAccessibleRow(listId);
        String mode = ListPatternMatcher.normalizeMode((String) row.get("match_mode"));
        List<String> values = readValueStrings(row);
        return ListPatternMatcher.test(mode, values, sample);
    }

    public ListPatternMatcher.TestResult testDraftValues(String matchMode, List<String> values, String sample) {
        return ListPatternMatcher.test(matchMode, values, sample);
    }

    /** Loads snapshots for all referenced lists for evaluation or runtime export. */
    public Map<Long, ListSnapshot> snapshotsByIds(Iterable<Long> listIds, String tenantId) {
        Map<Long, ListSnapshot> out = new LinkedHashMap<>();
        var jdbc = schema.jdbc();
        for (Long id : listIds) {
            if (id == null || out.containsKey(id)) continue;
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM rm_value_list WHERE id = :id",
                    new MapSqlParameterSource("id", id));
            if (rows.isEmpty()) continue;
            Map<String, Object> row = rows.get(0);
            String mode = ListPatternMatcher.normalizeMode((String) row.get("match_mode"));
            List<String> values = readValueStringsForTenant(row, tenantId);
            out.put(id, new ListSnapshot(id, (String) row.get("name"), mode, values));
        }
        return out;
    }

    public List<Map<String, Object>> availableManagedLists(String tenantKey) {
        if (managedLists == null) {
            return List.of();
        }
        Long platformId = tenants.findByKeyOrId(tenantKey).map(t -> t.getId()).orElse(null);
        if (platformId == null) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (var ml : managedLists.availableTo(platformId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", ml.id());
            m.put("name", ml.name());
            m.put("uniqueIdentifier", ml.uniqueIdentifier());
            m.put("active", ml.active());
            m.put("entryCount", ml.entryCount());
            out.add(m);
        }
        return out;
    }

    /** Creates an internal option value list for a template OPTION variable. */
    @Transactional
    public long createOptionList(String name, String description, List<EntryInput> options) {
        var jdbc = schema.jdbc();
        String user = tenants.currentUser();
        Timestamp now = Timestamp.from(Instant.now());
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update("""
                INSERT INTO rm_value_list
                    (uuid, tenant_id, name, description, match_mode, created_by, created_at, updated_by, updated_at)
                VALUES
                    (:uuid, NULL, :name, :description, 'EXACT', :user, :now, :user, :now)
                """,
                new MapSqlParameterSource()
                        .addValue("uuid", UUID.randomUUID().toString())
                        .addValue("name", name)
                        .addValue("description", trimOrNull(description))
                        .addValue("user", user)
                        .addValue("now", now),
                kh, new String[]{"id"});
        long listId = requireKey(kh);
        insertEntries(listId, options);
        return listId;
    }

    /** Replaces entries of an internal option list preserving mild-to-strong rank and meaning. */
    @Transactional
    public void replaceOptionEntries(long listId, List<EntryInput> options) {
        schema.jdbc().update("DELETE FROM rm_value_list_entry WHERE list_id = :id",
                new MapSqlParameterSource("id", listId));
        insertEntries(listId, options);
    }

    public List<Map<String, Object>> entriesOf(long listId) {
        return readEntries(loadAccessibleRow(listId));
    }

    private Map<String, Object> loadAccessibleRow(long listId) {
        List<Map<String, Object>> rows = schema.jdbc().queryForList("""
                SELECT l.id, l.uuid, l.tenant_id, l.name, l.description, l.match_mode,
                       l.reference_list_id, l.managed_list_id,
                       l.created_by, l.created_at, l.updated_by, l.updated_at,
                       (SELECT count(*) FROM rm_value_list_entry e WHERE e.list_id = l.id) AS entry_count
                  FROM rm_value_list l
                 WHERE l.id = :id
                """, new MapSqlParameterSource("id", listId));
        if (rows.isEmpty()) {
            throw new NoSuchElementException("Value list " + listId + " not found.");
        }
        Map<String, Object> row = rows.get(0);
        String tenantId = (String) row.get("tenant_id");
        if (tenantId != null && !tenants.maySee(tenantId)) {
            throw new NoSuchElementException("Value list " + listId + " not found.");
        }
        return row;
    }

    private List<Map<String, Object>> readEntries(Map<String, Object> listRow) {
        Long refId = asLong(listRow.get("reference_list_id"));
        if (refId != null && referenceLists != null) {
            List<Map<String, Object>> refOut = new ArrayList<>();
            for (var v : referenceLists.valuesOf(refId)) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", v.id());
                item.put("techValue", v.value());
                item.put("label", v.label() != null ? v.label() : v.value());
                item.put("color", v.colour());
                refOut.add(item);
            }
            if (!refOut.isEmpty()) {
                return refOut;
            }
        }

        Long managedId = asLong(listRow.get("managed_list_id"));
        String tenantId = (String) listRow.get("tenant_id");
        if (managedId != null && managedLists != null && tenantId != null) {
            Long platformId = tenants.findByKeyOrId(tenantId).map(t -> t.getId()).orElse(null);
            if (platformId != null) {
                List<String> keys = managedLists.activeKeys(managedId, platformId, LocalDate.now());
                List<Map<String, Object>> out = new ArrayList<>(keys.size());
                int pos = 0;
                for (String key : keys) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", ++pos);
                    item.put("techValue", key);
                    item.put("label", key);
                    out.add(item);
                }
                return out;
            }
        }

        long listId = ((Number) listRow.get("id")).longValue();
        List<Map<String, Object>> rows = schema.jdbc().queryForList("""
                SELECT id, tech_value, label, code, color, meaning, position
                  FROM rm_value_list_entry
                 WHERE list_id = :id
                 ORDER BY position, id
                """, new MapSqlParameterSource("id", listId));
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        int idx = 0;
        for (Map<String, Object> r : rows) {
            idx++;
            String rawMeaning = (String) r.get("meaning");
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", ((Number) r.get("id")).longValue());
            item.put("techValue", r.get("tech_value"));
            item.put("label", r.get("label"));
            item.put("code", r.get("code"));
            item.put("color", r.get("color"));
            item.put("meaning", rawMeaning);
            item.put("effectiveMeaning", rawMeaning != null ? rawMeaning : "NEUTRAL");
            item.put("rank", idx);
            out.add(item);
        }
        return out;
    }

    private List<String> readValueStrings(Map<String, Object> listRow) {
        return readEntries(listRow).stream()
                .map(m -> String.valueOf(m.get("techValue")))
                .toList();
    }

    private List<String> readValueStringsForTenant(Map<String, Object> listRow, String tenantId) {
        Long managedId = asLong(listRow.get("managed_list_id"));
        if (managedId != null && managedLists != null && tenantId != null) {
            Long platformId = tenants.findByKeyOrId(tenantId).map(t -> t.getId()).orElse(null);
            if (platformId != null) {
                return managedLists.activeKeys(managedId, platformId, LocalDate.now());
            }
        }
        return readValueStrings(listRow);
    }

    private void insertEntries(long listId, List<EntryInput> entries) {
        if (entries == null || entries.isEmpty()) return;
        var jdbc = schema.jdbc();
        MapSqlParameterSource[] batch = new MapSqlParameterSource[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            EntryInput e = entries.get(i);
            batch[i] = new MapSqlParameterSource()
                    .addValue("listId", listId)
                    .addValue("techValue", e.techValue())
                    .addValue("label", e.label() == null || e.label().isBlank() ? e.techValue() : e.label())
                    .addValue("code", trimOrNull(e.code()))
                    .addValue("color", trimOrNull(e.color()))
                    .addValue("meaning", normalizeMeaning(e.meaning()))
                    .addValue("position", i);
        }
        jdbc.batchUpdate("""
                INSERT INTO rm_value_list_entry (list_id, tech_value, label, code, color, meaning, position)
                VALUES (:listId, :techValue, :label, :code, :color, :meaning, :position)
                """, batch);
    }

    public static String normalizeMeaning(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String up = raw.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (up) {
            case "PASS", "CHECK", "STOP", "NEUTRAL" -> up;
            default -> throw new IllegalArgumentException(
                    "Unsupported option meaning '" + raw + "'. Use PASS, CHECK, STOP, or NEUTRAL.");
        };
    }

    private Map<String, Object> toListSummary(Map<String, Object> r) {
        String tenantId = (String) r.get("tenant_id");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", ((Number) r.get("id")).longValue());
        out.put("uuid", r.get("uuid"));
        out.put("tenantId", tenantId);
        out.put("tenantName", tenants.displayName(tenantId));
        out.put("name", r.get("name"));
        out.put("description", r.get("description"));
        out.put("matchMode", ListPatternMatcher.normalizeMode((String) r.get("match_mode")));
        out.put("referenceListId", asLong(r.get("reference_list_id")));
        out.put("managedListId", asLong(r.get("managed_list_id")));
        out.put("entryCount", r.get("entry_count") instanceof Number n ? n.intValue() : 0);
        out.put("createdBy", r.get("created_by"));
        out.put("createdAt", r.get("created_at"));
        out.put("updatedBy", r.get("updated_by"));
        out.put("updatedAt", r.get("updated_at"));
        return out;
    }

    private static List<EntryInput> normalizeEntries(List<EntryInput> entries, List<String> values) {
        List<EntryInput> out = new ArrayList<>();
        if (entries != null && !entries.isEmpty()) {
            for (EntryInput e : entries) {
                if (e != null && e.techValue() != null && !e.techValue().isEmpty()) {
                    out.add(new EntryInput(e.techValue(),
                            e.label() != null && !e.label().isBlank() ? e.label() : e.techValue(),
                            e.code(), e.color(), e.meaning()));
                }
            }
            return out;
        }
        if (values != null) {
            for (String v : values) {
                if (v != null && !v.isEmpty()) {
                    out.add(new EntryInput(v, v, null, null));
                }
            }
        }
        return out;
    }

    private static Long asLong(Object o) {
        return o instanceof Number n ? n.longValue() : null;
    }

    private static long requireKey(KeyHolder kh) {
        Number key = kh.getKey();
        if (key == null) {
            throw new IllegalStateException("Database did not return generated primary key.");
        }
        return key.longValue();
    }

    private static String trimOrNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
