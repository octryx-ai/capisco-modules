package ai.octryx.capisco.modules.rulemanager.service;

import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalCodec;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalCodec.DiffResult;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalCodec.PublicationDocument;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalCodec.PublishedRuleEntry;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule;
import ai.octryx.capisco.modules.rulemanager.canonical.RuleValidation;
import ai.octryx.capisco.modules.rulemanager.engine.FuzzySearch;
import ai.octryx.capisco.modules.rulemanager.engine.ListPatternMatcher;
import ai.octryx.capisco.modules.rulemanager.engine.RuleEvaluator.ListSnapshot;
import ai.octryx.capisco.modules.rulemanager.engine.RuleEvaluator.ScoreBound;
import ai.octryx.capisco.modules.rulemanager.module.RuleManagerExceptionHandler.ConflictException;
import ai.octryx.capisco.modules.rulemanager.store.RuleManagerSchema;
import ai.octryx.capisco.modules.rulemanager.tenant.TenantAccess;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;

/**
 * Manages tenant-scoped rule sets, editable drafts, immutable publications,
 * four-eyes activation workflows, value-level diffs, and runtime snapshots.
 */
@Service
public class RuleSetService {

    private final RuleManagerSchema schema;
    private final TemplateService templates;
    private final ValueListService valueLists;
    private final TenantAccess tenants;

    public RuleSetService(RuleManagerSchema schema,
                          TemplateService templates,
                          ValueListService valueLists,
                          TenantAccess tenants) {
        this.schema = schema;
        this.templates = templates;
        this.valueLists = valueLists;
        this.tenants = tenants;
    }

    public record CreateRuleSetRequest(
            String tenantId,
            Long templateId,
            String name,
            String description,
            Boolean fourEyes) {}

    public record UpdateRuleSetRequest(
            String name,
            String description,
            Boolean fourEyes) {}

    public record SaveRuleRequest(
            CanonicalRule rule,
            Integer expectedVersion,
            Integer position) {}

    public record MoveRuleRequest(
            String ruleUuid,
            String direction, // UP, DOWN, TO_POSITION
            Integer targetPosition) {}

    public record MoveToGroupRequest(
            String ruleUuid,
            String group,
            Boolean placeInGroupBlock) {}

    public record GatherGroupRequest(String group) {}

    public record MoveBlockRequest(List<String> ruleUuids, Integer targetPosition) {}

    public record ReorderRulesRequest(List<String> orderedRuleUuids) {}

    public record BulkActionRequest(
            List<String> ruleUuids,
            String action, // ACTIVATE, DEACTIVATE, SET_GROUP, DELETE
            String group) {}

    public record ReviewRequest(String note) {}

    public record PublishRequest(String changeNote) {}

    public record CheckRuleRequest(String ruleUuid, Integer position, CanonicalRule rule) {}

    public record EvaluationSide(
            long ruleSetId,
            String tenantId,
            String label,
            List<CanonicalRule> rules,
            Map<String, ScoreBound> scoreBounds,
            Map<Long, ListSnapshot> lists) {}

    public List<Map<String, Object>> list(String tenantFilter, boolean includeRetired) {
        var params = new MapSqlParameterSource();
        StringBuilder sql = new StringBuilder("""
                SELECT rs.*, t.name AS template_name, t.tech_name AS template_tech_name,
                       p.version_number AS active_version, p.rule_count AS active_rule_count,
                       p.published_at AS active_published_at,
                       d.id AS draft_id, d.version AS draft_version,
                       (SELECT count(*) FROM rm_draft_rule dr WHERE dr.draft_id = d.id) AS draft_rule_count,
                       (SELECT count(*) FROM rm_publication pp
                         WHERE pp.rule_set_id = rs.id AND pp.status = 'READY_FOR_REVIEW') AS pending_review_count
                  FROM rm_rule_set rs
                  JOIN rm_template t ON t.id = rs.template_id
                  LEFT JOIN rm_publication p ON p.id = rs.active_publication_id
                  LEFT JOIN rm_draft d ON d.rule_set_id = rs.id
                 WHERE 1 = 1
                """);
        sql.append(tenants.andFilter("rs.tenant_id", params, "visibleTenants"));
        if (!includeRetired) {
            sql.append(" AND rs.retired_at IS NULL");
        }
        if (tenantFilter != null && !tenantFilter.isBlank()) {
            sql.append(" AND rs.tenant_id = :tf");
            params.addValue("tf", tenantFilter.trim());
        }
        sql.append(" ORDER BY lower(rs.name), rs.id");

        List<Map<String, Object>> rows = schema.jdbc().queryForList(sql.toString(), params);
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            out.add(toRuleSetSummary(r));
        }
        return out;
    }

    public Map<String, Object> getWorkspace(long ruleSetId) {
        Map<String, Object> rs = loadAccessibleRuleSet(ruleSetId);
        long templateId = ((Number) rs.get("template_id")).longValue();
        String tenantId = (String) rs.get("tenant_id");

        Map<String, Object> out = toRuleSetSummary(rs);
        out.put("template", templates.get(templateId));
        out.put("variables", templates.variablesForTenant(templateId, tenantId));
        out.put("decisionVariable", templates.resolveDecisionVariable(templateId));
        out.put("lists", valueLists.listVisible(tenantId, null));

        Long activePubId = asLong(rs.get("active_publication_id"));
        if (activePubId != null) {
            out.put("activePublication", getPublication(activePubId));
        }
        Long draftId = asLong(rs.get("draft_id"));
        if (draftId != null) {
            out.put("draft", getDraft(draftId));
        }
        out.put("pendingPublications", listPublications(ruleSetId, "READY_FOR_REVIEW", 20));
        return out;
    }

    @Transactional
    public Map<String, Object> create(CreateRuleSetRequest req) {
        if (req == null || req.name() == null || req.name().isBlank()) {
            throw new IllegalArgumentException("Rule set name is required.");
        }
        String name = req.name().trim();
        if (name.length() > 200) {
            throw new IllegalArgumentException("Rule set name must be at most 200 characters.");
        }
        if (req.templateId() == null) {
            throw new IllegalArgumentException("Template is required.");
        }
        String tenantId = tenants.resolveWritableTenant(req.tenantId());
        Map<String, Object> tpl = templates.loadRow(req.templateId());
        if (tpl.get("retired_at") != null) {
            throw new IllegalStateException("Cannot create a rule set on a retired template.");
        }

        Integer dup = schema.jdbc().queryForObject("""
                SELECT count(*) FROM rm_rule_set
                 WHERE tenant_id = :tid AND lower(name) = lower(:name) AND retired_at IS NULL
                """, new MapSqlParameterSource("tid", tenantId).addValue("name", name), Integer.class);
        if (dup != null && dup > 0) {
            throw new IllegalStateException("Tenant already has an active rule set named '" + name + "'.");
        }

        Timestamp now = Timestamp.from(Instant.now());
        KeyHolder kh = new GeneratedKeyHolder();
        schema.jdbc().update("""
                INSERT INTO rm_rule_set
                    (uuid, tenant_id, template_id, name, description, four_eyes, created_by, created_at, updated_at)
                VALUES
                    (:uuid, :tenantId, :templateId, :name, :desc, :fourEyes, :user, :now, :now)
                """,
                new MapSqlParameterSource()
                        .addValue("uuid", UUID.randomUUID().toString())
                        .addValue("tenantId", tenantId)
                        .addValue("templateId", req.templateId())
                        .addValue("name", name)
                        .addValue("desc", trimOrNull(req.description()))
                        .addValue("fourEyes", Boolean.TRUE.equals(req.fourEyes()))
                        .addValue("user", tenants.currentUser())
                        .addValue("now", now),
                kh, new String[]{"id"});

        long id = requireKey(kh);
        return getWorkspace(id);
    }

    @Transactional
    public Map<String, Object> update(long ruleSetId, UpdateRuleSetRequest req) {
        Map<String, Object> existing = loadAccessibleRuleSet(ruleSetId);
        if (req == null) {
            throw new IllegalArgumentException("Update payload is required.");
        }
        String name = req.name() != null && !req.name().isBlank() ? req.name().trim() : (String) existing.get("name");
        String desc = req.description() != null ? trimOrNull(req.description()) : (String) existing.get("description");
        boolean fourEyes = req.fourEyes() != null ? req.fourEyes() : Boolean.TRUE.equals(existing.get("four_eyes"));

        schema.jdbc().update("""
                UPDATE rm_rule_set SET name = :name, description = :desc, four_eyes = :fourEyes, updated_at = :now
                 WHERE id = :id
                """,
                new MapSqlParameterSource()
                        .addValue("id", ruleSetId)
                        .addValue("name", name)
                        .addValue("desc", desc)
                        .addValue("fourEyes", fourEyes)
                        .addValue("now", Timestamp.from(Instant.now())));
        return getWorkspace(ruleSetId);
    }

    @Transactional
    public void retire(long ruleSetId) {
        loadAccessibleRuleSet(ruleSetId);
        schema.jdbc().update("UPDATE rm_rule_set SET retired_at = :now WHERE id = :id",
                new MapSqlParameterSource("id", ruleSetId).addValue("now", Timestamp.from(Instant.now())));
    }

    // ------------------------------------------------------------------ Drafts

    @Transactional
    public Map<String, Object> openOrGetDraft(long ruleSetId) {
        Map<String, Object> rs = loadAccessibleRuleSet(ruleSetId);
        Long existingDraftId = asLong(rs.get("draft_id"));
        if (existingDraftId != null) {
            return getDraft(existingDraftId);
        }

        Long activePubId = asLong(rs.get("active_publication_id"));
        String user = tenants.currentUser();
        Timestamp now = Timestamp.from(Instant.now());

        KeyHolder kh = new GeneratedKeyHolder();
        schema.jdbc().update("""
                INSERT INTO rm_draft
                    (uuid, rule_set_id, base_publication_id, version, created_by, created_at, updated_by, updated_at)
                VALUES
                    (:uuid, :rsId, :basePubId, 1, :user, :now, :user, :now)
                """,
                new MapSqlParameterSource()
                        .addValue("uuid", UUID.randomUUID().toString())
                        .addValue("rsId", ruleSetId)
                        .addValue("basePubId", activePubId)
                        .addValue("user", user)
                        .addValue("now", now),
                kh, new String[]{"id"});

        long draftId = requireKey(kh);

        if (activePubId != null) {
            PublicationDocument doc = loadPublicationDocument(activePubId);
            int pos = 1;
            for (PublishedRuleEntry entry : doc.rules()) {
                insertDraftRuleRow(draftId, entry.uuid(), pos++, entry.rule(), user, now);
            }
        }
        return getDraft(draftId);
    }

    public Map<String, Object> getDraft(long draftId) {
        Map<String, Object> draftRow = loadAccessibleDraft(draftId);
        List<Map<String, Object>> ruleRows = schema.jdbc().queryForList("""
                SELECT id, uuid, position, rule_number, name, active, default_rule, pinned,
                       canonical_json, rule_hash, row_version, updated_by, updated_at
                  FROM rm_draft_rule
                 WHERE draft_id = :did
                 ORDER BY position, id
                """, new MapSqlParameterSource("did", draftId));

        List<Map<String, Object>> rules = new ArrayList<>(ruleRows.size());
        for (Map<String, Object> rr : ruleRows) {
            CanonicalRule parsed = CanonicalCodec.readRule((String) rr.get("canonical_json"));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", ((Number) rr.get("id")).longValue());
            item.put("uuid", rr.get("uuid"));
            item.put("position", ((Number) rr.get("position")).intValue());
            item.put("ruleNumber", rr.get("rule_number"));
            item.put("name", rr.get("name"));
            item.put("active", Boolean.TRUE.equals(rr.get("active")));
            item.put("defaultRule", Boolean.TRUE.equals(rr.get("default_rule")));
            item.put("pinned", Boolean.TRUE.equals(rr.get("pinned")));
            item.put("ruleHash", rr.get("rule_hash"));
            item.put("version", ((Number) rr.get("row_version")).intValue());
            item.put("updatedBy", rr.get("updated_by"));
            item.put("updatedAt", rr.get("updated_at"));
            item.put("rule", parsed);
            rules.add(item);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", ((Number) draftRow.get("id")).longValue());
        out.put("uuid", draftRow.get("uuid"));
        out.put("ruleSetId", ((Number) draftRow.get("rule_set_id")).longValue());
        out.put("basePublicationId", asLong(draftRow.get("base_publication_id")));
        out.put("version", ((Number) draftRow.get("version")).intValue());
        out.put("createdBy", draftRow.get("created_by"));
        out.put("createdAt", draftRow.get("created_at"));
        out.put("updatedBy", draftRow.get("updated_by"));
        out.put("updatedAt", draftRow.get("updated_at"));
        out.put("rules", rules);
        return out;
    }

    @Transactional
    public void discardDraft(long ruleSetId) {
        loadAccessibleRuleSet(ruleSetId);
        schema.jdbc().update("DELETE FROM rm_draft WHERE rule_set_id = :rsId",
                new MapSqlParameterSource("rsId", ruleSetId));
    }

    /** Restores any historical publication of a rule set into a fresh editable draft (safe 2-click rollback). */
    @Transactional
    public Map<String, Object> restorePublicationAsDraft(long ruleSetId, long publicationId) {
        loadAccessibleRuleSet(ruleSetId);
        PublicationDocument doc = loadPublicationDocumentForRuleSet(ruleSetId, publicationId);

        schema.jdbc().update("DELETE FROM rm_draft WHERE rule_set_id = :rsId",
                new MapSqlParameterSource("rsId", ruleSetId));

        String user = tenants.currentUser();
        Timestamp now = Timestamp.from(Instant.now());
        KeyHolder kh = new GeneratedKeyHolder();
        schema.jdbc().update("""
                INSERT INTO rm_draft
                    (uuid, rule_set_id, base_publication_id, version, created_by, created_at, updated_by, updated_at)
                VALUES
                    (:uuid, :rsId, :basePubId, 1, :user, :now, :user, :now)
                """,
                new MapSqlParameterSource()
                        .addValue("uuid", UUID.randomUUID().toString())
                        .addValue("rsId", ruleSetId)
                        .addValue("basePubId", publicationId)
                        .addValue("user", user)
                        .addValue("now", now),
                kh, new String[]{"id"});

        long draftId = requireKey(kh);
        int pos = 1;
        for (PublishedRuleEntry entry : doc.rules()) {
            insertDraftRuleRow(draftId, entry.uuid(), pos++, entry.rule(), user, now);
        }
        return getDraft(draftId);
    }

    @Transactional
    public Map<String, Object> addRule(long ruleSetId, SaveRuleRequest req) {
        Map<String, Object> rs = loadAccessibleRuleSet(ruleSetId);
        long templateId = ((Number) rs.get("template_id")).longValue();
        String tenantId = (String) rs.get("tenant_id");
        long draftId = ((Number) openOrGetDraft(ruleSetId).get("id")).longValue();

        RuleValidation.validate(req == null ? null : req.rule(), templates.allowedVariableNamesForTenant(templateId, tenantId));

        Integer maxPos = schema.jdbc().queryForObject(
                "SELECT COALESCE(max(position), 0) FROM rm_draft_rule WHERE draft_id = :did",
                new MapSqlParameterSource("did", draftId), Integer.class);
        Integer maxNum = schema.jdbc().queryForObject(
                "SELECT COALESCE(max(rule_number), 0) FROM rm_draft_rule WHERE draft_id = :did",
                new MapSqlParameterSource("did", draftId), Integer.class);

        CanonicalRule normalized = req.rule().number() != null ? req.rule()
                : new CanonicalRule(req.rule().name(), req.rule().description(), (maxNum == null ? 0 : maxNum) + 1,
                req.rule().active(), req.rule().defaultRule(), req.rule().pinned(),
                req.rule().conditions(), req.rule().actions(), req.rule().scores(),
                req.rule().reviewBy(), req.rule().group(), req.rule().shadowOnly(), req.rule().externalRef());

        int count = maxPos == null ? 0 : maxPos;
        int pos = req.position() != null ? Math.max(1, Math.min(req.position(), count + 1)) : count + 1;
        if (pos <= count) {
            schema.jdbc().update(
                    "UPDATE rm_draft_rule SET position = position + 1 WHERE draft_id = :did AND position >= :pos",
                    new MapSqlParameterSource("did", draftId).addValue("pos", pos));
        }

        String uuid = UUID.randomUUID().toString();
        insertDraftRuleRow(draftId, uuid, pos, normalized, tenants.currentUser(), Timestamp.from(Instant.now()));
        bumpDraftVersion(draftId);
        return getDraft(draftId);
    }

    @Transactional
    public Map<String, Object> updateRule(long ruleSetId, String ruleUuid, SaveRuleRequest req) {
        Map<String, Object> rs = loadAccessibleRuleSet(ruleSetId);
        long templateId = ((Number) rs.get("template_id")).longValue();
        String tenantId = (String) rs.get("tenant_id");
        long draftId = ((Number) openOrGetDraft(ruleSetId).get("id")).longValue();

        RuleValidation.validate(req == null ? null : req.rule(), templates.allowedVariableNamesForTenant(templateId, tenantId));

        List<Map<String, Object>> rows = schema.jdbc().queryForList(
                "SELECT id, row_version FROM rm_draft_rule WHERE draft_id = :did AND uuid = :uuid",
                new MapSqlParameterSource("did", draftId).addValue("uuid", ruleUuid));
        if (rows.isEmpty()) {
            throw new NoSuchElementException("Rule '" + ruleUuid + "' not found in draft.");
        }
        int currentVersion = ((Number) rows.get(0).get("row_version")).intValue();
        if (req.expectedVersion() != null && req.expectedVersion() != currentVersion) {
            throw new ConflictException(
                    "This rule was modified by another session. Reload before saving.",
                    "STALE_VERSION", req.expectedVersion(), currentVersion);
        }

        String json = CanonicalCodec.toJson(req.rule());
        String hash = CanonicalCodec.sha256(json);
        schema.jdbc().update("""
                UPDATE rm_draft_rule
                   SET name = :name, rule_number = :num, active = :active,
                       default_rule = :def, pinned = :pinned,
                       canonical_json = :json, rule_hash = :hash,
                       row_version = row_version + 1, updated_by = :user, updated_at = :now
                 WHERE draft_id = :did AND uuid = :uuid
                """,
                new MapSqlParameterSource()
                        .addValue("did", draftId)
                        .addValue("uuid", ruleUuid)
                        .addValue("name", req.rule().name().trim())
                        .addValue("num", req.rule().number())
                        .addValue("active", req.rule().active())
                        .addValue("def", req.rule().defaultRule())
                        .addValue("pinned", req.rule().pinned())
                        .addValue("json", json)
                        .addValue("hash", hash)
                        .addValue("user", tenants.currentUser())
                        .addValue("now", Timestamp.from(Instant.now())));
        bumpDraftVersion(draftId);
        return getDraft(draftId);
    }

    @Transactional
    public Map<String, Object> duplicateRule(long ruleSetId, String ruleUuid) {
        loadAccessibleRuleSet(ruleSetId);
        long draftId = ((Number) openOrGetDraft(ruleSetId).get("id")).longValue();
        List<Map<String, Object>> rows = schema.jdbc().queryForList(
                "SELECT position, canonical_json FROM rm_draft_rule WHERE draft_id = :did AND uuid = :uuid",
                new MapSqlParameterSource("did", draftId).addValue("uuid", ruleUuid));
        if (rows.isEmpty()) {
            throw new NoSuchElementException("Rule '" + ruleUuid + "' not found in draft.");
        }
        int origPos = ((Number) rows.get(0).get("position")).intValue();
        CanonicalRule orig = CanonicalCodec.readRule((String) rows.get(0).get("canonical_json"));
        Integer maxNum = schema.jdbc().queryForObject(
                "SELECT COALESCE(max(rule_number), 0) FROM rm_draft_rule WHERE draft_id = :did",
                new MapSqlParameterSource("did", draftId), Integer.class);

        String copyName = orig.name().endsWith(" (copy)") ? orig.name() : orig.name() + " (copy)";
        if (copyName.length() > 250) copyName = copyName.substring(0, 250);
        CanonicalRule copy = new CanonicalRule(
                copyName, orig.description(), (maxNum == null ? 0 : maxNum) + 1,
                orig.active(), false, false, orig.conditions(), orig.actions(), orig.scores(),
                orig.reviewBy(), orig.group(), orig.shadowOnly(), orig.externalRef());

        int insertPos = origPos + 1;
        schema.jdbc().update(
                "UPDATE rm_draft_rule SET position = position + 1 WHERE draft_id = :did AND position >= :pos",
                new MapSqlParameterSource("did", draftId).addValue("pos", insertPos));
        insertDraftRuleRow(draftId, UUID.randomUUID().toString(), insertPos, copy,
                tenants.currentUser(), Timestamp.from(Instant.now()));
        bumpDraftVersion(draftId);
        return getDraft(draftId);
    }

    @Transactional
    public Map<String, Object> deleteRule(long ruleSetId, String ruleUuid) {
        loadAccessibleRuleSet(ruleSetId);
        long draftId = ((Number) openOrGetDraft(ruleSetId).get("id")).longValue();
        int deleted = schema.jdbc().update(
                "DELETE FROM rm_draft_rule WHERE draft_id = :did AND uuid = :uuid",
                new MapSqlParameterSource("did", draftId).addValue("uuid", ruleUuid));
        if (deleted == 0) {
            throw new NoSuchElementException("Rule '" + ruleUuid + "' not found in draft.");
        }
        renumberPositions(draftId);
        bumpDraftVersion(draftId);
        return getDraft(draftId);
    }

    @Transactional
    public Map<String, Object> moveRule(long ruleSetId, MoveRuleRequest req) {
        if (req == null || req.ruleUuid() == null || req.ruleUuid().isBlank()) {
            throw new IllegalArgumentException("ruleUuid is required.");
        }
        loadAccessibleRuleSet(ruleSetId);
        long draftId = ((Number) openOrGetDraft(ruleSetId).get("id")).longValue();
        List<String> uuids = new ArrayList<>(schema.jdbc().queryForList(
                "SELECT uuid FROM rm_draft_rule WHERE draft_id = :did ORDER BY position, id",
                new MapSqlParameterSource("did", draftId), String.class));

        int currentIdx = uuids.indexOf(req.ruleUuid());
        if (currentIdx < 0) {
            throw new NoSuchElementException("Rule '" + req.ruleUuid() + "' not found in draft.");
        }
        int targetIdx;
        String dir = req.direction() == null ? "TO_POSITION" : req.direction().trim().toUpperCase(Locale.ROOT);
        targetIdx = switch (dir) {
            case "UP" -> Math.max(0, currentIdx - 1);
            case "DOWN" -> Math.min(uuids.size() - 1, currentIdx + 1);
            case "TO_POSITION" -> {
                if (req.targetPosition() == null) {
                    throw new IllegalArgumentException("targetPosition is required for TO_POSITION.");
                }
                yield Math.max(0, Math.min(uuids.size() - 1, req.targetPosition() - 1));
            }
            default -> throw new IllegalArgumentException("Unsupported move direction: " + req.direction());
        };

        if (targetIdx != currentIdx) {
            String moved = uuids.remove(currentIdx);
            uuids.add(targetIdx, moved);
            MapSqlParameterSource[] batch = new MapSqlParameterSource[uuids.size()];
            for (int i = 0; i < uuids.size(); i++) {
                batch[i] = new MapSqlParameterSource("did", draftId)
                        .addValue("uuid", uuids.get(i))
                        .addValue("pos", i + 1);
            }
            schema.jdbc().batchUpdate(
                    "UPDATE rm_draft_rule SET position = :pos WHERE draft_id = :did AND uuid = :uuid",
                    batch);
            bumpDraftVersion(draftId);
        }
        return getDraft(draftId);
    }

    /**
     * Assigns a draft rule to a target group (or null for Ungrouped) and optionally places it
     * right at the end of that group's existing block in execution order.
     */
    @Transactional
    public Map<String, Object> moveRuleToGroup(long ruleSetId, MoveToGroupRequest req) {
        if (req == null || req.ruleUuid() == null || req.ruleUuid().isBlank()) {
            throw new IllegalArgumentException("ruleUuid is required.");
        }
        loadAccessibleRuleSet(ruleSetId);
        long draftId = ((Number) openOrGetDraft(ruleSetId).get("id")).longValue();
        String targetGroup = trimOrNull(req.group());
        boolean placeInBlock = req.placeInGroupBlock() == null || req.placeInGroupBlock();

        List<Map<String, Object>> rows = schema.jdbc().queryForList(
                "SELECT uuid, canonical_json FROM rm_draft_rule WHERE draft_id = :did ORDER BY position, id",
                new MapSqlParameterSource("did", draftId));

        int currentIdx = -1;
        CanonicalRule currentRule = null;
        List<String> uuids = new ArrayList<>(rows.size());
        List<String> groups = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            String u = (String) rows.get(i).get("uuid");
            CanonicalRule r = CanonicalCodec.readRule((String) rows.get(i).get("canonical_json"));
            uuids.add(u);
            groups.add(trimOrNull(r.group()));
            if (u.equals(req.ruleUuid())) {
                currentIdx = i;
                currentRule = r;
            }
        }
        if (currentIdx < 0 || currentRule == null) {
            throw new NoSuchElementException("Rule '" + req.ruleUuid() + "' not found in draft.");
        }

        // Update rule's group metadata
        CanonicalRule updated = new CanonicalRule(
                currentRule.name(), currentRule.description(), currentRule.number(),
                currentRule.active(), currentRule.defaultRule(), currentRule.pinned(),
                currentRule.conditions(), currentRule.actions(), currentRule.scores(),
                currentRule.reviewBy(), targetGroup, currentRule.shadowOnly(), currentRule.externalRef());
        String json = CanonicalCodec.toJson(updated);
        schema.jdbc().update("""
                UPDATE rm_draft_rule
                   SET canonical_json = :json, rule_hash = :hash,
                       row_version = row_version + 1, updated_by = :user, updated_at = :now
                 WHERE draft_id = :did AND uuid = :uuid
                """,
                new MapSqlParameterSource()
                        .addValue("did", draftId)
                        .addValue("uuid", req.ruleUuid())
                        .addValue("json", json)
                        .addValue("hash", CanonicalCodec.sha256(json))
                        .addValue("user", tenants.currentUser())
                        .addValue("now", Timestamp.from(Instant.now())));

        // Optionally place rule at the end of the target group's existing block
        if (placeInBlock && targetGroup != null) {
            uuids.remove(currentIdx);
            groups.remove(currentIdx);
            int lastGroupIdx = -1;
            for (int i = 0; i < groups.size(); i++) {
                if (targetGroup.equalsIgnoreCase(groups.get(i))) {
                    lastGroupIdx = i;
                }
            }
            int insertIdx = lastGroupIdx >= 0 ? lastGroupIdx + 1 : currentIdx;
            if (insertIdx > uuids.size()) insertIdx = uuids.size();
            uuids.add(insertIdx, req.ruleUuid());
            if (insertIdx != currentIdx) {
                MapSqlParameterSource[] batch = new MapSqlParameterSource[uuids.size()];
                for (int i = 0; i < uuids.size(); i++) {
                    batch[i] = new MapSqlParameterSource("did", draftId)
                            .addValue("uuid", uuids.get(i))
                            .addValue("pos", i + 1);
                }
                schema.jdbc().batchUpdate(
                        "UPDATE rm_draft_rule SET position = :pos WHERE draft_id = :did AND uuid = :uuid",
                        batch);
            }
        }
        bumpDraftVersion(draftId);
        return getDraft(draftId);
    }

    /**
     * Gathers all draft rules belonging to the given group into a single contiguous block
     * starting at the position of the first rule in that group (preserving internal relative order).
     */
    @Transactional
    public Map<String, Object> gatherGroup(long ruleSetId, GatherGroupRequest req) {
        String targetGroup = req == null ? null : trimOrNull(req.group());
        if (targetGroup == null) {
            throw new IllegalArgumentException("group is required.");
        }
        loadAccessibleRuleSet(ruleSetId);
        long draftId = ((Number) openOrGetDraft(ruleSetId).get("id")).longValue();

        List<Map<String, Object>> rows = schema.jdbc().queryForList(
                "SELECT uuid, canonical_json FROM rm_draft_rule WHERE draft_id = :did ORDER BY position, id",
                new MapSqlParameterSource("did", draftId));

        List<String> inGroup = new ArrayList<>();
        List<String> beforeFirst = new ArrayList<>();
        List<String> afterFirst = new ArrayList<>();
        boolean seenFirst = false;

        for (Map<String, Object> row : rows) {
            String u = (String) row.get("uuid");
            CanonicalRule r = CanonicalCodec.readRule((String) row.get("canonical_json"));
            String g = trimOrNull(r.group());
            if (targetGroup.equalsIgnoreCase(g)) {
                seenFirst = true;
                inGroup.add(u);
            } else if (!seenFirst) {
                beforeFirst.add(u);
            } else {
                afterFirst.add(u);
            }
        }

        if (inGroup.size() <= 1) {
            return getDraft(draftId);
        }

        List<String> reordered = new ArrayList<>(rows.size());
        reordered.addAll(beforeFirst);
        reordered.addAll(inGroup);
        reordered.addAll(afterFirst);

        MapSqlParameterSource[] batch = new MapSqlParameterSource[reordered.size()];
        for (int i = 0; i < reordered.size(); i++) {
            batch[i] = new MapSqlParameterSource("did", draftId)
                    .addValue("uuid", reordered.get(i))
                    .addValue("pos", i + 1);
        }
        schema.jdbc().batchUpdate(
                "UPDATE rm_draft_rule SET position = :pos WHERE draft_id = :did AND uuid = :uuid",
                batch);
        bumpDraftVersion(draftId);
        return getDraft(draftId);
    }

    /**
     * Moves one or more draft rules as a single contiguous block (preserving their relative order)
     * to 1-based {@code targetPosition}, shifting surrounding rules atomically.
     */
    @Transactional
    public Map<String, Object> moveBlock(long ruleSetId, MoveBlockRequest req) {
        if (req == null || req.ruleUuids() == null || req.ruleUuids().isEmpty()) {
            throw new IllegalArgumentException("At least one ruleUuid is required.");
        }
        if (req.targetPosition() == null) {
            throw new IllegalArgumentException("targetPosition is required.");
        }
        loadAccessibleRuleSet(ruleSetId);
        long draftId = ((Number) openOrGetDraft(ruleSetId).get("id")).longValue();

        List<String> allUuids = schema.jdbc().queryForList(
                "SELECT uuid FROM rm_draft_rule WHERE draft_id = :did ORDER BY position, id",
                new MapSqlParameterSource("did", draftId), String.class);

        Set<String> moveSet = new LinkedHashSet<>(req.ruleUuids());
        List<String> moving = new ArrayList<>();
        List<String> staying = new ArrayList<>();
        for (String u : allUuids) {
            if (moveSet.contains(u)) moving.add(u);
            else staying.add(u);
        }
        if (moving.isEmpty()) {
            throw new NoSuchElementException("None of the specified rules were found in draft.");
        }

        int insertIdx = Math.max(0, Math.min(staying.size(), req.targetPosition() - 1));
        List<String> reordered = new ArrayList<>(allUuids.size());
        reordered.addAll(staying.subList(0, insertIdx));
        reordered.addAll(moving);
        reordered.addAll(staying.subList(insertIdx, staying.size()));

        if (!reordered.equals(allUuids)) {
            applyOrder(draftId, reordered);
        }
        return getDraft(draftId);
    }

    /**
     * Restores an exact rule order (e.g. lossless Undo after a block move or group gather).
     */
    @Transactional
    public Map<String, Object> reorderRules(long ruleSetId, ReorderRulesRequest req) {
        if (req == null || req.orderedRuleUuids() == null || req.orderedRuleUuids().isEmpty()) {
            throw new IllegalArgumentException("orderedRuleUuids is required.");
        }
        loadAccessibleRuleSet(ruleSetId);
        long draftId = ((Number) openOrGetDraft(ruleSetId).get("id")).longValue();

        List<String> current = schema.jdbc().queryForList(
                "SELECT uuid FROM rm_draft_rule WHERE draft_id = :did ORDER BY position, id",
                new MapSqlParameterSource("did", draftId), String.class);
        Set<String> valid = new LinkedHashSet<>(current);
        List<String> next = new ArrayList<>(current.size());
        Set<String> seen = new LinkedHashSet<>();
        for (String u : req.orderedRuleUuids()) {
            if (valid.contains(u) && seen.add(u)) {
                next.add(u);
            }
        }
        for (String u : current) {
            if (seen.add(u)) {
                next.add(u);
            }
        }
        if (!next.equals(current)) {
            applyOrder(draftId, next);
        }
        return getDraft(draftId);
    }

    private void applyOrder(long draftId, List<String> orderedUuids) {
        MapSqlParameterSource[] batch = new MapSqlParameterSource[orderedUuids.size()];
        for (int i = 0; i < orderedUuids.size(); i++) {
            batch[i] = new MapSqlParameterSource("did", draftId)
                    .addValue("uuid", orderedUuids.get(i))
                    .addValue("pos", i + 1);
        }
        schema.jdbc().batchUpdate(
                "UPDATE rm_draft_rule SET position = :pos WHERE draft_id = :did AND uuid = :uuid",
                batch);
        bumpDraftVersion(draftId);
    }

    /** Executes an atomic bulk action (ACTIVATE, DEACTIVATE, SET_GROUP, DELETE) on selected draft rules. */
    @Transactional
    public Map<String, Object> bulkDraftAction(long ruleSetId, BulkActionRequest req) {
        if (req == null || req.ruleUuids() == null || req.ruleUuids().isEmpty()) {
            throw new IllegalArgumentException("At least one ruleUuid is required.");
        }
        String action = req.action() == null ? "" : req.action().trim().toUpperCase(Locale.ROOT);
        loadAccessibleRuleSet(ruleSetId);
        long draftId = ((Number) openOrGetDraft(ruleSetId).get("id")).longValue();

        Set<String> targetSet = new LinkedHashSet<>(req.ruleUuids());
        int affected = 0;

        if ("DELETE".equals(action)) {
            affected = schema.jdbc().update(
                    "DELETE FROM rm_draft_rule WHERE draft_id = :did AND uuid IN (:uuids)",
                    new MapSqlParameterSource("did", draftId).addValue("uuids", targetSet));
            if (affected > 0) {
                renumberPositions(draftId);
            }
        } else if ("ACTIVATE".equals(action) || "DEACTIVATE".equals(action)
                || "SET_GROUP".equals(action) || "SET_SHADOW".equals(action) || "CLEAR_SHADOW".equals(action)) {
            List<Map<String, Object>> rows = schema.jdbc().queryForList(
                    "SELECT uuid, canonical_json FROM rm_draft_rule WHERE draft_id = :did AND uuid IN (:uuids)",
                    new MapSqlParameterSource("did", draftId).addValue("uuids", targetSet));
            String user = tenants.currentUser();
            Timestamp now = Timestamp.from(Instant.now());
            String cleanGroup = req.group() == null || req.group().isBlank() ? null : req.group().trim();
            List<MapSqlParameterSource> batch = new ArrayList<>(rows.size());
            for (Map<String, Object> r : rows) {
                CanonicalRule cur = CanonicalCodec.readRule((String) r.get("canonical_json"));
                boolean nextActive = switch (action) {
                    case "ACTIVATE" -> true;
                    case "DEACTIVATE" -> false;
                    default -> Boolean.TRUE.equals(cur.active());
                };
                String nextGroup = "SET_GROUP".equals(action) ? cleanGroup : cur.group();
                boolean nextShadow = switch (action) {
                    case "SET_SHADOW" -> true;
                    case "CLEAR_SHADOW" -> false;
                    default -> Boolean.TRUE.equals(cur.shadowOnly());
                };
                CanonicalRule updated = new CanonicalRule(
                        cur.name(), cur.description(), cur.number(), nextActive,
                        cur.defaultRule(), cur.pinned(), cur.conditions(), cur.actions(),
                        cur.scores(), cur.reviewBy(), nextGroup, nextShadow, cur.externalRef());
                String json = CanonicalCodec.toJson(updated);
                batch.add(new MapSqlParameterSource()
                        .addValue("did", draftId)
                        .addValue("uuid", r.get("uuid"))
                        .addValue("active", nextActive)
                        .addValue("json", json)
                        .addValue("hash", CanonicalCodec.sha256(json))
                        .addValue("user", user)
                        .addValue("now", now));
            }
            if (!batch.isEmpty()) {
                schema.jdbc().batchUpdate("""
                        UPDATE rm_draft_rule
                           SET active = :active, canonical_json = :json, rule_hash = :hash,
                               row_version = row_version + 1, updated_by = :user, updated_at = :now
                         WHERE draft_id = :did AND uuid = :uuid
                        """, batch.toArray(MapSqlParameterSource[]::new));
                affected = batch.size();
            }
        } else {
            throw new IllegalArgumentException("Unsupported bulk action '" + req.action()
                    + "'. Use ACTIVATE, DEACTIVATE, SET_GROUP, or DELETE.");
        }

        if (affected > 0) {
            bumpDraftVersion(draftId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("affectedCount", affected);
        out.put("draft", getDraft(draftId));
        return out;
    }

    // ------------------------------------------------------------ Publications

    @Transactional
    public Map<String, Object> publish(long ruleSetId) {
        return publish(ruleSetId, null);
    }

    @Transactional
    public Map<String, Object> publish(long ruleSetId, PublishRequest req) {
        Map<String, Object> rs = loadAccessibleRuleSet(ruleSetId);
        Long draftId = asLong(rs.get("draft_id"));
        if (draftId == null) {
            throw new IllegalStateException("Open a draft and make changes before publishing.");
        }

        List<PublishedRuleEntry> entries = loadDraftRuleEntries(draftId);
        String templateTechName = (String) rs.get("template_tech_name");
        PublicationDocument doc = new PublicationDocument(
                1, ruleSetId, (String) rs.get("name"), (String) rs.get("tenant_id"), templateTechName, entries);
        String docJson = CanonicalCodec.toJson(doc);
        String contentHash = CanonicalCodec.sha256(docJson);

        Integer nextVer = schema.jdbc().queryForObject(
                "SELECT COALESCE(max(version_number), 0) + 1 FROM rm_publication WHERE rule_set_id = :rsId",
                new MapSqlParameterSource("rsId", ruleSetId), Integer.class);
        int versionNumber = nextVer == null ? 1 : nextVer;

        boolean fourEyes = Boolean.TRUE.equals(rs.get("four_eyes"));
        String status = fourEyes ? "READY_FOR_REVIEW" : "ACTIVATED";
        String user = tenants.currentUser();
        Timestamp now = Timestamp.from(Instant.now());
        String changeNote = req == null ? null : trimOrNull(req.changeNote());

        if (!fourEyes) {
            schema.jdbc().update("""
                    UPDATE rm_publication SET status = 'SUPERSEDED'
                     WHERE rule_set_id = :rsId AND status = 'ACTIVATED'
                    """, new MapSqlParameterSource("rsId", ruleSetId));
        }

        KeyHolder kh = new GeneratedKeyHolder();
        schema.jdbc().update("""
                INSERT INTO rm_publication
                    (uuid, rule_set_id, version_number, status, content_hash, document_json, rule_count,
                     published_by, published_at, change_note, reviewed_by, reviewed_at)
                VALUES
                    (:uuid, :rsId, :ver, :status, :hash, :doc, :cnt,
                     :user, :now, :changeNote, :revBy, :revAt)
                """,
                new MapSqlParameterSource()
                        .addValue("uuid", UUID.randomUUID().toString())
                        .addValue("rsId", ruleSetId)
                        .addValue("ver", versionNumber)
                        .addValue("status", status)
                        .addValue("hash", contentHash)
                        .addValue("doc", docJson)
                        .addValue("cnt", entries.size())
                        .addValue("user", user)
                        .addValue("now", now)
                        .addValue("changeNote", changeNote)
                        .addValue("revBy", fourEyes ? null : user)
                        .addValue("revAt", fourEyes ? null : now),
                kh, new String[]{"id"});

        long pubId = requireKey(kh);
        if (!fourEyes) {
            schema.jdbc().update(
                    "UPDATE rm_rule_set SET active_publication_id = :pubId, updated_at = :now WHERE id = :rsId",
                    new MapSqlParameterSource("pubId", pubId).addValue("now", now).addValue("rsId", ruleSetId));
        }
        schema.jdbc().update("DELETE FROM rm_draft WHERE id = :did", new MapSqlParameterSource("did", draftId));
        return getPublication(pubId);
    }

    @Transactional
    public Map<String, Object> activatePublication(long publicationId, ReviewRequest req) {
        Map<String, Object> pub = loadAccessiblePublication(publicationId);
        if (!"READY_FOR_REVIEW".equals(pub.get("status"))) {
            throw new IllegalStateException("Only publications in READY_FOR_REVIEW status can be activated.");
        }
        long ruleSetId = ((Number) pub.get("rule_set_id")).longValue();
        Map<String, Object> rs = loadAccessibleRuleSet(ruleSetId);
        String reviewer = tenants.currentUser();
        String publisher = (String) pub.get("published_by");

        if (Boolean.TRUE.equals(rs.get("four_eyes")) && reviewer.equalsIgnoreCase(publisher)) {
            throw new IllegalStateException(
                    "Four-eyes approval is enabled: the author who published this version cannot activate it.");
        }

        Timestamp now = Timestamp.from(Instant.now());
        schema.jdbc().update("""
                UPDATE rm_publication SET status = 'SUPERSEDED'
                 WHERE rule_set_id = :rsId AND status = 'ACTIVATED'
                """, new MapSqlParameterSource("rsId", ruleSetId));
        schema.jdbc().update("""
                UPDATE rm_publication
                   SET status = 'ACTIVATED', reviewed_by = :rev, reviewed_at = :now, review_note = :note
                 WHERE id = :id
                """,
                new MapSqlParameterSource()
                        .addValue("id", publicationId)
                        .addValue("rev", reviewer)
                        .addValue("now", now)
                        .addValue("note", req == null ? null : trimOrNull(req.note())));
        schema.jdbc().update(
                "UPDATE rm_rule_set SET active_publication_id = :pubId, updated_at = :now WHERE id = :rsId",
                new MapSqlParameterSource("pubId", publicationId).addValue("now", now).addValue("rsId", ruleSetId));
        return getPublication(publicationId);
    }

    @Transactional
    public Map<String, Object> rejectPublication(long publicationId, ReviewRequest req) {
        Map<String, Object> pub = loadAccessiblePublication(publicationId);
        if (!"READY_FOR_REVIEW".equals(pub.get("status"))) {
            throw new IllegalStateException("Only publications in READY_FOR_REVIEW status can be rejected.");
        }
        schema.jdbc().update("""
                UPDATE rm_publication
                   SET status = 'REJECTED', reviewed_by = :rev, reviewed_at = :now, review_note = :note
                 WHERE id = :id
                """,
                new MapSqlParameterSource()
                        .addValue("id", publicationId)
                        .addValue("rev", tenants.currentUser())
                        .addValue("now", Timestamp.from(Instant.now()))
                        .addValue("note", req == null ? null : trimOrNull(req.note())));
        return getPublication(publicationId);
    }

    public List<Map<String, Object>> listPublications(Long ruleSetId, String statusFilter, int limit) {
        int safeLimit = Math.max(1, Math.min(limit <= 0 ? 100 : limit, 2000));
        var params = new MapSqlParameterSource();
        StringBuilder sql = new StringBuilder("""
                SELECT p.id, p.uuid, p.rule_set_id, p.version_number, p.status, p.content_hash, p.rule_count,
                       p.published_by, p.published_at, p.change_note, p.reviewed_by, p.reviewed_at, p.review_note,
                       rs.name AS rule_set_name, rs.tenant_id
                  FROM rm_publication p
                  JOIN rm_rule_set rs ON rs.id = p.rule_set_id
                 WHERE 1 = 1
                """);
        sql.append(tenants.andFilter("rs.tenant_id", params, "visibleTenants"));
        if (ruleSetId != null) {
            sql.append(" AND p.rule_set_id = :rsId");
            params.addValue("rsId", ruleSetId);
        }
        if (statusFilter != null && !statusFilter.isBlank()) {
            sql.append(" AND p.status = :st");
            params.addValue("st", statusFilter.trim().toUpperCase(Locale.ROOT));
        }
        sql.append(" ORDER BY p.published_at DESC, p.id DESC FETCH FIRST ").append(safeLimit).append(" ROWS ONLY");

        List<Map<String, Object>> rows = schema.jdbc().queryForList(sql.toString(), params);
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            out.add(toPublicationSummary(r));
        }
        return out;
    }

    public Map<String, Object> getPublication(long publicationId) {
        Map<String, Object> row = loadAccessiblePublication(publicationId);
        Map<String, Object> out = toPublicationSummary(row);
        PublicationDocument doc = CanonicalCodec.readDocument((String) row.get("document_json"));
        out.put("rules", doc.rules());
        return out;
    }

    public DiffResult diff(long ruleSetId, Long fromPublicationId, Long toPublicationId, boolean toDraft) {
        Map<String, Object> rs = loadAccessibleRuleSet(ruleSetId);
        List<PublishedRuleEntry> fromRules;
        if (fromPublicationId != null) {
            fromRules = loadPublicationDocumentForRuleSet(ruleSetId, fromPublicationId).rules();
        } else {
            Long activeId = asLong(rs.get("active_publication_id"));
            fromRules = activeId == null ? List.of() : loadPublicationDocumentForRuleSet(ruleSetId, activeId).rules();
        }

        List<PublishedRuleEntry> toRules;
        if (toDraft) {
            Long draftId = asLong(rs.get("draft_id"));
            if (draftId == null) {
                throw new IllegalStateException("No open draft exists for rule set " + ruleSetId + ".");
            }
            toRules = loadDraftRuleEntries(draftId);
        } else if (toPublicationId != null) {
            toRules = loadPublicationDocumentForRuleSet(ruleSetId, toPublicationId).rules();
        } else {
            throw new IllegalArgumentException("Provide toPublicationId or set toDraft=true.");
        }
        return CanonicalCodec.diff(fromRules, toRules);
    }

    // --------------------------------------------------- Evaluation & Runtime

    /**
     * Deep fuzzy search across a rule set's draft (or active publication): searches rule names,
     * descriptions, rule numbers, condition variables (tech &amp; display names), inline values,
     * action outputs, AND entries inside every referenced managed value list.
     */
    public List<Map<String, Object>> searchRules(long ruleSetId, String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        Map<String, Object> rs = loadAccessibleRuleSet(ruleSetId);
        long templateId = ((Number) rs.get("template_id")).longValue();
        String tenantId = (String) rs.get("tenant_id");
        Long draftId = asLong(rs.get("draft_id"));
        Long activeId = asLong(rs.get("active_publication_id"));

        List<PublishedRuleEntry> entries;
        if (draftId != null) {
            entries = loadDraftRuleEntries(draftId);
        } else if (activeId != null) {
            entries = loadPublicationDocumentForRuleSet(ruleSetId, activeId).rules();
        } else {
            return List.of();
        }

        Map<String, String> varDisplayNames = new LinkedHashMap<>();
        for (Map<String, Object> v : templates.variablesOf(templateId, true)) {
            varDisplayNames.put(String.valueOf(v.get("techName")).toUpperCase(Locale.ROOT), String.valueOf(v.get("name")));
        }

        List<CanonicalRule> allRules = entries.stream().map(PublishedRuleEntry::rule).toList();
        Map<Long, ListSnapshot> lists = valueLists.snapshotsByIds(collectReferencedListIds(allRules), tenantId);

        List<Map<String, Object>> matches = new ArrayList<>();
        for (PublishedRuleEntry entry : entries) {
            CanonicalRule rule = entry.rule();
            List<FuzzySearch.Candidate> candidates = new ArrayList<>();
            if (rule.name() != null) candidates.add(new FuzzySearch.Candidate("name", rule.name()));
            if (rule.description() != null) candidates.add(new FuzzySearch.Candidate("description", rule.description()));
            if (rule.group() != null) candidates.add(new FuzzySearch.Candidate("group", rule.group()));
            if (rule.externalRef() != null) candidates.add(new FuzzySearch.Candidate("ref", rule.externalRef()));
            if (rule.number() != null) {
                candidates.add(new FuzzySearch.Candidate("ruleNumber", "#" + rule.number()));
                candidates.add(new FuzzySearch.Candidate("ruleNumber", String.valueOf(rule.number())));
            }
            for (var cond : rule.conditions()) {
                String varTech = cond.variable() != null && cond.variable().techName() != null
                        ? cond.variable().techName() : "";
                if (!varTech.isEmpty()) {
                    candidates.add(new FuzzySearch.Candidate("variable", varTech));
                    String disp = varDisplayNames.get(varTech.toUpperCase(Locale.ROOT));
                    if (disp != null) candidates.add(new FuzzySearch.Candidate("variable", disp));
                }
                collectSearchCandidates(varTech, cond.value(), lists, candidates);
            }
            for (var act : rule.actions()) {
                String varTech = act.variable() != null && act.variable().techName() != null
                        ? act.variable().techName() : "";
                if (!varTech.isEmpty()) candidates.add(new FuzzySearch.Candidate("action", varTech));
                collectSearchCandidates("action:" + varTech, act.value(), lists, candidates);
            }

            List<FuzzySearch.FieldMatch> hits = FuzzySearch.matchAllTokens(query, candidates);
            if (!hits.isEmpty()) {
                int totalScore = hits.stream().mapToInt(FuzzySearch.FieldMatch::score).sum() / hits.size();
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("uuid", entry.uuid());
                m.put("position", entry.position());
                m.put("ruleNumber", rule.number());
                m.put("name", rule.name());
                m.put("score", totalScore);
                m.put("matches", hits);
                matches.add(m);
            }
        }
        matches.sort((a, b) -> Integer.compare(((Number) b.get("score")).intValue(), ((Number) a.get("score")).intValue()));
        return matches;
    }

    private static void collectSearchCandidates(String label,
                                                CanonicalRule.Value val,
                                                Map<Long, ListSnapshot> lists,
                                                List<FuzzySearch.Candidate> out) {
        if (val == null) return;
        if (val instanceof CanonicalRule.TextValue tv) {
            for (String s : tv.values()) {
                if (s != null && !s.isBlank()) out.add(new FuzzySearch.Candidate("condition:" + label, s));
            }
        } else if (val instanceof CanonicalRule.EntryValue ev) {
            for (var e : ev.entries()) {
                if (e.techValue() != null) out.add(new FuzzySearch.Candidate("condition:" + label, e.techValue()));
            }
        } else if (val instanceof CanonicalRule.NumberValue nv) {
            for (var r : nv.ranges()) {
                if (r.low() != null) out.add(new FuzzySearch.Candidate("condition:" + label, r.low().toPlainString()));
                if (r.high() != null) out.add(new FuzzySearch.Candidate("condition:" + label, r.high().toPlainString()));
            }
        } else if (val instanceof CanonicalRule.ListRefValue lv) {
            ListSnapshot snap = lists.get(lv.listId());
            String listLabel = "list:" + (snap != null ? snap.name() : (lv.listName() != null ? lv.listName() : "#" + lv.listId()));
            out.add(new FuzzySearch.Candidate(listLabel, snap != null ? snap.name() : String.valueOf(lv.listName())));
            if (snap != null) {
                for (String item : snap.entries()) {
                    if (item != null && !item.isBlank()) {
                        out.add(new FuzzySearch.Candidate(listLabel, item));
                    }
                }
            }
        } else if (val instanceof CanonicalRule.CompositeValue cv) {
            for (var t : cv.terms()) {
                collectSearchCandidates(label, t.value(), lists, out);
            }
        }
    }

    /** Resolves an active publication, explicit publication, or draft for simulation/debugging. */
    public EvaluationSide resolveEvaluationSide(Long ruleSetId, Long publicationId, Long draftId) {
        long rsId;
        List<CanonicalRule> rules;
        String label;

        if (draftId != null) {
            Map<String, Object> draft = loadAccessibleDraft(draftId);
            rsId = ((Number) draft.get("rule_set_id")).longValue();
            rules = loadDraftRuleEntries(draftId).stream().map(PublishedRuleEntry::rule).toList();
            label = "draft #" + draftId;
        } else if (publicationId != null) {
            Map<String, Object> pub = loadAccessiblePublication(publicationId);
            rsId = ((Number) pub.get("rule_set_id")).longValue();
            rules = CanonicalCodec.readDocument((String) pub.get("document_json")).rules().stream()
                    .map(PublishedRuleEntry::rule).toList();
            label = "v" + pub.get("version_number");
        } else if (ruleSetId != null) {
            Map<String, Object> rs = loadAccessibleRuleSet(ruleSetId);
            rsId = ruleSetId;
            Long activeId = asLong(rs.get("active_publication_id"));
            if (activeId != null) {
                Map<String, Object> pub = loadAccessiblePublication(activeId);
                rules = CanonicalCodec.readDocument((String) pub.get("document_json")).rules().stream()
                        .map(PublishedRuleEntry::rule).toList();
                label = "active v" + pub.get("version_number");
            } else {
                Long openDraft = asLong(rs.get("draft_id"));
                if (openDraft == null) {
                    throw new IllegalStateException("Rule set " + ruleSetId + " has no active version or open draft.");
                }
                rules = loadDraftRuleEntries(openDraft).stream().map(PublishedRuleEntry::rule).toList();
                label = "draft #" + openDraft;
            }
        } else {
            throw new IllegalArgumentException("Supply ruleSetId, publicationId, or draftId.");
        }

        Map<String, Object> rs = loadAccessibleRuleSet(rsId);
        long templateId = ((Number) rs.get("template_id")).longValue();
        String tenantId = (String) rs.get("tenant_id");

        Map<String, ScoreBound> bounds = scoreBoundsOf(templateId);
        Set<Long> listIds = collectReferencedListIds(rules);
        Map<Long, ListSnapshot> lists = valueLists.snapshotsByIds(listIds, tenantId);
        return new EvaluationSide(rsId, tenantId, label, rules, bounds, lists);
    }

    /**
     * Runtime snapshot payload for external rule engines (e.g. {@code canonical-rule-engine}),
     * carrying the active publication's rules and referenced lists with their {@code match_mode}.
     */
    public Map<String, Object> runtimeSnapshot(long ruleSetId) {
        Map<String, Object> rs = loadAccessibleRuleSet(ruleSetId);
        Long activePubId = asLong(rs.get("active_publication_id"));
        if (activePubId == null) {
            throw new NoSuchElementException("Rule set " + ruleSetId + " has no activated publication.");
        }
        Map<String, Object> pub = loadAccessiblePublication(activePubId);
        PublicationDocument doc = CanonicalCodec.readDocument((String) pub.get("document_json"));
        List<CanonicalRule> rules = doc.rules().stream().map(PublishedRuleEntry::rule).toList();
        String tenantId = (String) rs.get("tenant_id");
        Map<Long, ListSnapshot> lists = valueLists.snapshotsByIds(collectReferencedListIds(rules), tenantId);

        List<Map<String, Object>> wireLists = new ArrayList<>();
        for (ListSnapshot snap : lists.values()) {
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("id", snap.id());
            l.put("name", snap.name());
            l.put("match_mode", ListPatternMatcher.wireMode(snap.matchMode()));
            l.put("values", snap.entries());
            wireLists.add(l);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("contractVersion", 1);
        out.put("ruleSetId", ruleSetId);
        out.put("tenantId", tenantId);
        out.put("name", rs.get("name"));
        out.put("template", rs.get("template_tech_name"));
        out.put("publicationId", activePubId);
        out.put("versionNumber", pub.get("version_number"));
        out.put("contentHash", pub.get("content_hash"));
        out.put("rules", rules);
        out.put("lists", wireLists);
        return out;
    }

    // ---------------------------------------------------------------- Helpers

    public Map<String, Object> loadAccessibleRuleSet(long ruleSetId) {
        List<Map<String, Object>> rows = schema.jdbc().queryForList("""
                SELECT rs.*, t.name AS template_name, t.tech_name AS template_tech_name,
                       t.event_table, t.event_id_column, t.event_time_column,
                       t.datasource_key, t.event_query, t.event_by_id_query, t.query_params_json,
                       p.version_number AS active_version, p.rule_count AS active_rule_count,
                       p.published_at AS active_published_at,
                       d.id AS draft_id, d.version AS draft_version,
                       (SELECT count(*) FROM rm_draft_rule dr WHERE dr.draft_id = d.id) AS draft_rule_count,
                       (SELECT count(*) FROM rm_publication pp
                         WHERE pp.rule_set_id = rs.id AND pp.status = 'READY_FOR_REVIEW') AS pending_review_count
                  FROM rm_rule_set rs
                  JOIN rm_template t ON t.id = rs.template_id
                  LEFT JOIN rm_publication p ON p.id = rs.active_publication_id
                  LEFT JOIN rm_draft d ON d.rule_set_id = rs.id
                 WHERE rs.id = :id
                """, new MapSqlParameterSource("id", ruleSetId));
        if (rows.isEmpty()) {
            throw new NoSuchElementException("Rule set " + ruleSetId + " not found.");
        }
        Map<String, Object> row = rows.get(0);
        tenants.requireVisible((String) row.get("tenant_id"));
        return row;
    }

    private Map<String, Object> loadAccessibleDraft(long draftId) {
        List<Map<String, Object>> rows = schema.jdbc().queryForList("""
                SELECT d.*, rs.tenant_id
                  FROM rm_draft d
                  JOIN rm_rule_set rs ON rs.id = d.rule_set_id
                 WHERE d.id = :id
                """, new MapSqlParameterSource("id", draftId));
        if (rows.isEmpty()) {
            throw new NoSuchElementException("Draft " + draftId + " not found.");
        }
        tenants.requireVisible((String) rows.get(0).get("tenant_id"));
        return rows.get(0);
    }

    private Map<String, Object> loadAccessiblePublication(long publicationId) {
        List<Map<String, Object>> rows = schema.jdbc().queryForList("""
                SELECT p.*, rs.name AS rule_set_name, rs.tenant_id
                  FROM rm_publication p
                  JOIN rm_rule_set rs ON rs.id = p.rule_set_id
                 WHERE p.id = :id
                """, new MapSqlParameterSource("id", publicationId));
        if (rows.isEmpty()) {
            throw new NoSuchElementException("Publication " + publicationId + " not found.");
        }
        tenants.requireVisible((String) rows.get(0).get("tenant_id"));
        return rows.get(0);
    }

    private PublicationDocument loadPublicationDocument(long publicationId) {
        Map<String, Object> row = loadAccessiblePublication(publicationId);
        return CanonicalCodec.readDocument((String) row.get("document_json"));
    }

    private PublicationDocument loadPublicationDocumentForRuleSet(long ruleSetId, long publicationId) {
        Map<String, Object> row = loadAccessiblePublication(publicationId);
        if (((Number) row.get("rule_set_id")).longValue() != ruleSetId) {
            throw new IllegalArgumentException("Publication " + publicationId + " does not belong to rule set " + ruleSetId + ".");
        }
        return CanonicalCodec.readDocument((String) row.get("document_json"));
    }

    private List<PublishedRuleEntry> loadDraftRuleEntries(long draftId) {
        List<Map<String, Object>> rows = schema.jdbc().queryForList("""
                SELECT uuid, position, canonical_json, rule_hash
                  FROM rm_draft_rule
                 WHERE draft_id = :did
                 ORDER BY position, id
                """, new MapSqlParameterSource("did", draftId));
        List<PublishedRuleEntry> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            out.add(new PublishedRuleEntry(
                    (String) r.get("uuid"),
                    ((Number) r.get("position")).intValue(),
                    (String) r.get("rule_hash"),
                    CanonicalCodec.readRule((String) r.get("canonical_json"))));
        }
        return out;
    }

    private void insertDraftRuleRow(long draftId, String uuid, int pos, CanonicalRule rule,
                                    String user, Timestamp now) {
        String json = CanonicalCodec.toJson(rule);
        String hash = CanonicalCodec.sha256(json);
        schema.jdbc().update("""
                INSERT INTO rm_draft_rule
                    (uuid, draft_id, position, rule_number, name, active, default_rule, pinned,
                     canonical_json, rule_hash, row_version, updated_by, updated_at)
                VALUES
                    (:uuid, :did, :pos, :num, :name, :active, :def, :pinned,
                     :json, :hash, 1, :user, :now)
                """,
                new MapSqlParameterSource()
                        .addValue("uuid", uuid)
                        .addValue("did", draftId)
                        .addValue("pos", pos)
                        .addValue("num", rule.number())
                        .addValue("name", rule.name().trim())
                        .addValue("active", rule.active())
                        .addValue("def", rule.defaultRule())
                        .addValue("pinned", rule.pinned())
                        .addValue("json", json)
                        .addValue("hash", hash)
                        .addValue("user", user)
                        .addValue("now", now));
    }

    private void renumberPositions(long draftId) {
        List<Long> ids = schema.jdbc().queryForList(
                "SELECT id FROM rm_draft_rule WHERE draft_id = :did ORDER BY position, id",
                new MapSqlParameterSource("did", draftId), Long.class);
        if (ids.isEmpty()) return;
        MapSqlParameterSource[] batch = new MapSqlParameterSource[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            batch[i] = new MapSqlParameterSource("pos", i + 1).addValue("id", ids.get(i));
        }
        schema.jdbc().batchUpdate("UPDATE rm_draft_rule SET position = :pos WHERE id = :id", batch);
    }

    private void bumpDraftVersion(long draftId) {
        schema.jdbc().update("""
                UPDATE rm_draft SET version = version + 1, updated_by = :user, updated_at = :now
                 WHERE id = :id
                """,
                new MapSqlParameterSource("id", draftId)
                        .addValue("user", tenants.currentUser())
                        .addValue("now", Timestamp.from(Instant.now())));
    }

    private Set<String> allowedVariablesOf(long templateId) {
        List<String> vars = schema.jdbc().queryForList(
                "SELECT upper(tech_name) FROM rm_variable WHERE template_id = :tid AND active = true",
                new MapSqlParameterSource("tid", templateId), String.class);
        return Set.copyOf(vars);
    }

    private Map<String, ScoreBound> scoreBoundsOf(long templateId) {
        List<Map<String, Object>> rows = schema.jdbc().queryForList(
                "SELECT upper(tech_name) AS k, score_min, score_max FROM rm_variable WHERE template_id = :tid AND io_type = 'SCORE'",
                new MapSqlParameterSource("tid", templateId));
        Map<String, ScoreBound> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            BigDecimal min = r.get("score_min") instanceof Number n ? BigDecimal.valueOf(n.longValue()) : null;
            BigDecimal max = r.get("score_max") instanceof Number n ? BigDecimal.valueOf(n.longValue()) : null;
            out.put((String) r.get("k"), new ScoreBound(min, max));
        }
        return out;
    }

    private static Set<Long> collectReferencedListIds(List<CanonicalRule> rules) {
        Set<Long> ids = new LinkedHashSet<>();
        for (CanonicalRule r : rules) {
            for (var c : r.conditions()) {
                collectListIdsFromValue(c.value(), ids);
            }
        }
        return ids;
    }

    private static void collectListIdsFromValue(CanonicalRule.Value v, Set<Long> ids) {
        if (v instanceof CanonicalRule.ListRefValue ref) {
            ids.add(ref.listId());
        } else if (v instanceof CanonicalRule.CompositeValue comp) {
            for (var t : comp.terms()) {
                collectListIdsFromValue(t.value(), ids);
            }
        }
    }

    private Map<String, Object> toRuleSetSummary(Map<String, Object> r) {
        String tenantId = (String) r.get("tenant_id");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", ((Number) r.get("id")).longValue());
        out.put("uuid", r.get("uuid"));
        out.put("tenantId", tenantId);
        out.put("tenantName", tenants.displayName(tenantId));
        out.put("templateId", ((Number) r.get("template_id")).longValue());
        out.put("templateName", r.get("template_name"));
        out.put("templateTechName", r.get("template_tech_name"));
        out.put("name", r.get("name"));
        out.put("description", r.get("description"));
        out.put("fourEyes", Boolean.TRUE.equals(r.get("four_eyes")));
        out.put("activePublicationId", asLong(r.get("active_publication_id")));
        out.put("activeVersion", r.get("active_version"));
        out.put("activeRuleCount", r.get("active_rule_count") instanceof Number n ? n.intValue() : 0);
        out.put("activePublishedAt", r.get("active_published_at"));
        out.put("draftId", asLong(r.get("draft_id")));
        out.put("draftVersion", r.get("draft_version"));
        out.put("draftRuleCount", r.get("draft_rule_count") instanceof Number n ? n.intValue() : 0);
        out.put("pendingReviewCount", r.get("pending_review_count") instanceof Number n ? n.intValue() : 0);
        out.put("retired", r.get("retired_at") != null);
        out.put("createdBy", r.get("created_by"));
        out.put("createdAt", r.get("created_at"));
        out.put("updatedAt", r.get("updated_at"));
        return out;
    }

    private Map<String, Object> toPublicationSummary(Map<String, Object> r) {
        String tenantId = (String) r.get("tenant_id");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", ((Number) r.get("id")).longValue());
        out.put("uuid", r.get("uuid"));
        out.put("ruleSetId", ((Number) r.get("rule_set_id")).longValue());
        out.put("ruleSetName", r.get("rule_set_name"));
        out.put("tenantId", tenantId);
        out.put("tenantName", tenants.displayName(tenantId));
        out.put("versionNumber", ((Number) r.get("version_number")).intValue());
        out.put("status", r.get("status"));
        out.put("contentHash", r.get("content_hash"));
        out.put("ruleCount", r.get("rule_count") instanceof Number n ? n.intValue() : 0);
        out.put("publishedBy", r.get("published_by"));
        out.put("publishedAt", r.get("published_at"));
        out.put("changeNote", r.get("change_note"));
        out.put("reviewedBy", r.get("reviewed_by"));
        out.put("reviewedAt", r.get("reviewed_at"));
        out.put("reviewNote", r.get("review_note"));
        return out;
    }

    /**
     * Reconstructs the change timeline for a single rule from stored publication snapshots.
     */
    public List<Map<String, Object>> ruleHistory(long ruleSetId, String ruleUuid, Integer ruleNumber) {
        loadAccessibleRuleSet(ruleSetId);
        List<Map<String, Object>> pubs = schema.jdbc().queryForList("""
                SELECT id, version_number, status, document_json, published_by, published_at,
                       change_note, reviewed_by, reviewed_at, review_note
                  FROM rm_publication
                 WHERE rule_set_id = :rsId
                 ORDER BY version_number ASC
                 FETCH FIRST 200 ROWS ONLY
                """, new MapSqlParameterSource("rsId", ruleSetId));

        List<Map<String, Object>> timeline = new ArrayList<>();
        String prevHash = null;
        Integer prevPos = null;
        boolean existedBefore = false;

        for (Map<String, Object> p : pubs) {
            PublicationDocument doc = CanonicalCodec.readDocument((String) p.get("document_json"));
            PublishedRuleEntry match = null;
            for (PublishedRuleEntry entry : doc.rules()) {
                if (ruleUuid != null && ruleUuid.equals(entry.uuid())) {
                    match = entry;
                    break;
                }
            }
            if (match == null && ruleNumber != null) {
                for (PublishedRuleEntry entry : doc.rules()) {
                    if (ruleNumber.equals(entry.rule().number())) {
                        match = entry;
                        break;
                    }
                }
            }
            if (match == null) {
                if (existedBefore) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("publicationId", ((Number) p.get("id")).longValue());
                    item.put("versionNumber", ((Number) p.get("version_number")).intValue());
                    item.put("status", p.get("status"));
                    item.put("changeKind", "REMOVED");
                    item.put("publishedBy", p.get("published_by"));
                    item.put("publishedAt", p.get("published_at"));
                    item.put("changeNote", p.get("change_note"));
                    item.put("reviewNote", p.get("review_note"));
                    timeline.add(item);
                    existedBefore = false;
                    prevHash = null;
                    prevPos = null;
                }
                continue;
            }

            String curHash = match.ruleHash() != null ? match.ruleHash()
                    : CanonicalCodec.sha256(CanonicalCodec.toJson(match.rule()));
            String changeKind = null;
            if (!existedBefore) changeKind = "CREATED";
            else if (!curHash.equals(prevHash)) changeKind = "MODIFIED";
            else if (!Integer.valueOf(match.position()).equals(prevPos)) changeKind = "MOVED";

            if (changeKind != null) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("publicationId", ((Number) p.get("id")).longValue());
                item.put("versionNumber", ((Number) p.get("version_number")).intValue());
                item.put("status", p.get("status"));
                item.put("changeKind", changeKind);
                item.put("position", match.position());
                item.put("previousPosition", prevPos);
                item.put("publishedBy", p.get("published_by"));
                item.put("publishedAt", p.get("published_at"));
                item.put("changeNote", p.get("change_note"));
                item.put("reviewNote", p.get("review_note"));
                item.put("rule", match.rule());
                timeline.add(item);
            }
            existedBefore = true;
            prevHash = curHash;
            prevPos = match.position();
        }
        java.util.Collections.reverse(timeline);
        return timeline;
    }

    /**
     * Live inline shadowing & conflict check for an edited rule against all active rules
     * positioned above it in the current draft (or active publication).
     */
    public Map<String, Object> checkRuleShadowing(long ruleSetId, CheckRuleRequest req) {
        if (req == null || req.rule() == null) {
            return Map.of("warnings", List.of());
        }
        Map<String, Object> rs = loadAccessibleRuleSet(ruleSetId);
        CanonicalRule candidate = req.rule();
        if (!Boolean.TRUE.equals(candidate.active()) || Boolean.TRUE.equals(candidate.shadowOnly())) {
            return Map.of("warnings", List.of());
        }

        Long draftId = asLong(rs.get("draft_id"));
        Long activeId = asLong(rs.get("active_publication_id"));
        List<PublishedRuleEntry> entries = draftId != null
                ? loadDraftRuleEntries(draftId)
                : activeId != null ? loadPublicationDocumentForRuleSet(ruleSetId, activeId).rules() : List.of();

        int candPos = req.position() != null ? req.position() : entries.size() + 1;
        if (req.ruleUuid() != null) {
            for (PublishedRuleEntry e : entries) {
                if (req.ruleUuid().equals(e.uuid())) {
                    candPos = e.position();
                    break;
                }
            }
        }

        Set<String> candCondSigs = conditionSignatures(candidate);
        String candActionSig = CanonicalCodec.toJson(candidate.actions());
        List<Map<String, Object>> warnings = new ArrayList<>();

        for (PublishedRuleEntry earlier : entries) {
            if (earlier.position() >= candPos) break;
            if (req.ruleUuid() != null && req.ruleUuid().equals(earlier.uuid())) continue;
            CanonicalRule er = earlier.rule();
            if (!Boolean.TRUE.equals(er.active()) || Boolean.TRUE.equals(er.shadowOnly()) || er.actions().isEmpty()) continue;

            if (er.conditions().isEmpty()) {
                Map<String, Object> w = new LinkedHashMap<>();
                w.put("kind", "SHADOWED_BY_FALLBACK");
                w.put("conflict", !candActionSig.equals(CanonicalCodec.toJson(er.actions())));
                w.put("blockingPosition", earlier.position());
                w.put("blockingRuleNumber", er.number());
                w.put("blockingName", er.name());
                w.put("message", "Shadowed by unconditional fallback rule #" + earlier.position()
                        + " (" + er.name() + "). This rule can never decide unless moved above it.");
                warnings.add(w);
                break;
            }

            Set<String> earlierCondSigs = conditionSignatures(er);
            if (!earlierCondSigs.isEmpty() && candCondSigs.containsAll(earlierCondSigs)) {
                boolean conflict = !candActionSig.equals(CanonicalCodec.toJson(er.actions()));
                Map<String, Object> w = new LinkedHashMap<>();
                w.put("kind", "SHADOWED_BY_BROADER");
                w.put("conflict", conflict);
                w.put("blockingPosition", earlier.position());
                w.put("blockingRuleNumber", er.number());
                w.put("blockingName", er.name());
                w.put("message", (conflict ? "Decision conflict: " : "Redundant: ")
                        + "earlier rule #" + earlier.position() + " (" + er.name()
                        + ") matches a broader or identical set of conditions and will decide first.");
                warnings.add(w);
                if (warnings.size() >= 3) break;
            }
        }
        return Map.of("warnings", warnings);
    }

    private static Set<String> conditionSignatures(CanonicalRule rule) {
        Set<String> sigs = new LinkedHashSet<>();
        for (var c : rule.conditions()) {
            sigs.add(CanonicalCodec.toJson(c));
        }
        return sigs;
    }

    /**
     * Exports a portable promotion bundle containing the rule set's rules (from open draft or active
     * publication) together with every referenced Managed Value List for clean Dev/UAT -> Prod promotion.
     */
    public Map<String, Object> exportBundle(long ruleSetId, boolean useDraft) {
        Map<String, Object> rs = loadAccessibleRuleSet(ruleSetId);
        Long draftId = asLong(rs.get("draft_id"));
        Long activeId = asLong(rs.get("active_publication_id"));

        List<PublishedRuleEntry> entries;
        String source;
        if (useDraft && draftId != null) {
            entries = loadDraftRuleEntries(draftId);
            source = "draft";
        } else if (activeId != null) {
            Map<String, Object> pub = loadAccessiblePublication(activeId);
            entries = CanonicalCodec.readDocument((String) pub.get("document_json")).rules();
            source = "v" + pub.get("version_number");
        } else if (draftId != null) {
            entries = loadDraftRuleEntries(draftId);
            source = "draft";
        } else {
            entries = List.of();
            source = "empty";
        }

        List<CanonicalRule> rules = entries.stream().map(PublishedRuleEntry::rule).toList();
        String tenantId = (String) rs.get("tenant_id");
        Map<Long, ListSnapshot> snapshots = valueLists.snapshotsByIds(collectReferencedListIds(rules), tenantId);

        List<Map<String, Object>> portableLists = new ArrayList<>();
        for (ListSnapshot snap : snapshots.values()) {
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("id", snap.id());
            l.put("name", snap.name());
            l.put("matchMode", snap.matchMode());
            l.put("values", snap.entries());
            portableLists.add(l);
        }

        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("bundleVersion", 1);
        bundle.put("exportedAt", Instant.now().toString());
        bundle.put("ruleSetName", rs.get("name"));
        bundle.put("templateTechName", rs.get("template_tech_name"));
        bundle.put("templateName", rs.get("template_name"));
        bundle.put("source", source);
        bundle.put("ruleCount", rules.size());
        bundle.put("listCount", portableLists.size());
        bundle.put("rules", rules);
        bundle.put("lists", portableLists);
        return bundle;
    }

    /**
     * Tenant-scoped governance health summary across all visible active rule sets:
     * counts pending 4-eyes approvals, open drafts, expired/soon-expiring rules, and shadow-mode rules.
     */
    public Map<String, Object> healthSummary() {
        List<Map<String, Object>> visible = list(null, false);
        int openDrafts = 0;
        int pendingApprovals = 0;
        int expiredRules = 0;
        int expiringSoon = 0;
        int shadowRules = 0;
        int totalActiveRules = 0;
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);

        for (Map<String, Object> rs : visible) {
            long rsId = ((Number) rs.get("id")).longValue();
            if (rs.get("draftId") != null) openDrafts++;
            if (rs.get("pendingReviewCount") instanceof Number n) pendingApprovals += n.intValue();

            Long draftId = asLong(rs.get("draftId"));
            Long activeId = asLong(rs.get("activePublicationId"));
            List<CanonicalRule> rules = List.of();
            if (draftId != null) {
                rules = loadDraftRuleEntries(draftId).stream().map(PublishedRuleEntry::rule).toList();
            } else if (activeId != null) {
                rules = loadPublicationDocumentForRuleSet(rsId, activeId).rules().stream()
                        .map(PublishedRuleEntry::rule).toList();
            }
            for (CanonicalRule r : rules) {
                if (!Boolean.TRUE.equals(r.active())) continue;
                totalActiveRules++;
                if (Boolean.TRUE.equals(r.shadowOnly())) shadowRules++;
                if (r.reviewBy() != null && !r.reviewBy().isBlank()) {
                    try {
                        java.time.LocalDate due = java.time.LocalDate.parse(r.reviewBy().trim().substring(0, 10));
                        long days = java.time.temporal.ChronoUnit.DAYS.between(today, due);
                        if (days < 0) expiredRules++;
                        else if (days <= 7) expiringSoon++;
                    } catch (Exception ignored) {
                        // Ignore non-ISO strings
                    }
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalRuleSets", visible.size());
        out.put("openDraftsCount", openDrafts);
        out.put("pendingApprovalsCount", pendingApprovals);
        out.put("expiredRulesCount", expiredRules);
        out.put("expiringSoonRulesCount", expiringSoon);
        out.put("shadowRulesCount", shadowRules);
        out.put("totalActiveRules", totalActiveRules);
        return out;
    }

    private static Long asLong(Object o) {
        return o instanceof Number n ? n.longValue() : null;
    }

    private static long requireKey(KeyHolder kh) {
        Number key = kh.getKey();
        if (key == null) throw new IllegalStateException("Database did not return generated primary key.");
        return key.longValue();
    }

    private static String trimOrNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
