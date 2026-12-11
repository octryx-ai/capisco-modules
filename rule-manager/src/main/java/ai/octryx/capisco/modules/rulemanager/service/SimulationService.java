package ai.octryx.capisco.modules.rulemanager.service;

import ai.octryx.capisco.moduleapi.ModuleDataSources;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalCodec;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule;
import ai.octryx.capisco.modules.rulemanager.engine.RuleEvaluator;
import ai.octryx.capisco.modules.rulemanager.module.RuleManagerModule;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.EvaluationSide;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Interactive single-record debugger, generic dataset traffic replay/comparison,
 * and regression test-case suite runner.
 */
@Service
public class SimulationService {

    private static final Pattern SQL_IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_.]*");

    private final RuleManagerSchema schema;
    private final RuleSetService ruleSets;
    private final RuleEvaluator evaluator;
    private final TenantAccess tenants;
    private ModuleDataSources dataSources;

    public SimulationService(RuleManagerSchema schema,
                             RuleSetService ruleSets,
                             RuleEvaluator evaluator,
                             TenantAccess tenants) {
        this.schema = schema;
        this.ruleSets = ruleSets;
        this.evaluator = evaluator;
        this.tenants = tenants;
    }

    @Autowired(required = false)
    public void setDataSources(ModuleDataSources dataSources) {
        this.dataSources = dataSources;
    }

    public record ExplainRequest(
            Long ruleSetId,
            Long publicationId,
            Long draftId,
            String recordId,
            Map<String, String> values) {}

    public record ReplayRequest(
            Long ruleSetId,
            Long candidatePublicationId,
            Long candidateDraftId,
            Long baselinePublicationId,
            Integer limit,
            Boolean useRegisteredEvents,
            List<Map<String, String>> sampleEvents) {

        /** Convenience constructor for 5-arg callers. */
        public ReplayRequest(Long ruleSetId, Long candidatePublicationId, Long candidateDraftId,
                             Long baselinePublicationId, Integer limit) {
            this(ruleSetId, candidatePublicationId, candidateDraftId, baselinePublicationId, limit, null, null);
        }
    }

    public record CreateTestCaseRequest(
            String name,
            String description,
            Map<String, String> inputs,
            String expectedVariable,
            String expectedValue) {}

    public record SampleEventRequest(
            String externalId,
            String label,
            String description,
            List<String> tags,
            Map<String, String> payload,
            String expectedVariable,
            String expectedValue) {}

    public record TelemetryRequest(
            Long ruleSetId,
            Long publicationId,
            Long draftId,
            Integer limit,
            List<Map<String, String>> sampleEvents,
            Boolean useRegisteredEvents) {

        /** Convenience constructor for 5-arg callers. */
        public TelemetryRequest(Long ruleSetId, Long publicationId, Long draftId,
                                Integer limit, List<Map<String, String>> sampleEvents) {
            this(ruleSetId, publicationId, draftId, limit, sampleEvents, null);
        }
    }

    /**
     * Explains how every rule evaluates on a single record (from custom what-if values,
     * an optional bound event dataset record, or both combined).
     */
    public Map<String, Object> explain(ExplainRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("Explain request is required.");
        }
        EvaluationSide side = ruleSets.resolveEvaluationSide(req.ruleSetId(), req.publicationId(), req.draftId());
        Set<String> wanted = collectVariables(side.rules());
        Map<String, String> resolvedInputs = new LinkedHashMap<>();

        boolean hasRecord = req.recordId() != null && !req.recordId().isBlank();
        boolean hasCustom = req.values() != null && !req.values().isEmpty();
        boolean fromRegisteredEvent = false;

        if (hasRecord) {
            String recKey = req.recordId().trim();
            Map<String, String> reg = findRegisteredSampleEventPayload(side.ruleSetId(), recKey);
            if (reg != null) {
                resolvedInputs.putAll(reg);
                fromRegisteredEvent = true;
            } else {
                Map<String, String> loaded = loadEventRecord(side.ruleSetId(), recKey, wanted);
                resolvedInputs.putAll(loaded);
            }
        }
        if (hasCustom) {
            req.values().forEach((k, v) -> {
                if (k != null && !k.isBlank()) {
                    resolvedInputs.put(k.trim().toUpperCase(Locale.ROOT), v);
                }
            });
        }

        RuleEvaluator.Outcome outcome = evaluator.evaluate(
                side.rules(), resolvedInputs, side.scoreBounds(), side.lists());

        Map<String, Object> decidedBy = null;
        int firedCount = 0;
        int shadowedCount = 0;
        List<Map<String, Object>> traceRows = new ArrayList<>(outcome.traces().size());

        for (RuleEvaluator.RuleTrace t : outcome.traces()) {
            CanonicalRule rule = side.rules().get(t.ordinal());
            if (t.fired()) firedCount++;
            if (t.shadowed()) shadowedCount++;
            if (t.actionsApplied() && decidedBy == null) {
                decidedBy = Map.of(
                        "ordinal", t.ordinal(),
                        "position", t.ordinal() + 1,
                        "ruleNumber", t.ruleNumber() == null ? 0 : t.ruleNumber(),
                        "name", t.name());
            }

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ordinal", t.ordinal());
            row.put("position", t.ordinal() + 1);
            row.put("ruleNumber", t.ruleNumber());
            row.put("name", t.name());
            row.put("active", t.active());
            row.put("fired", t.fired());
            row.put("skipped", t.skipped());
            row.put("actionsApplied", t.actionsApplied());
            row.put("shadowed", t.shadowed());
            row.put("shadowOnly", t.shadowOnly());
            row.put("failedCondition", t.failedCondition());
            row.put("reason", t.reason());
            row.put("conditionCount", rule.conditions().size());

            if (t.failedCondition() != null && t.failedCondition() < rule.conditions().size()) {
                var fc = rule.conditions().get(t.failedCondition());
                String varName = fc.variable() != null ? fc.variable().techName() : null;
                Map<String, Object> failedDetail = new LinkedHashMap<>();
                failedDetail.put("index", t.failedCondition());
                failedDetail.put("variable", varName);
                failedDetail.put("operator", fc.operator());
                failedDetail.put("actualValue", varName == null ? null : resolvedInputs.get(varName.toUpperCase(Locale.ROOT)));
                row.put("failedConditionDetail", failedDetail);
            }
            if (!t.listMatches().isEmpty()) {
                row.put("listMatches", t.listMatches());
            }
            if (t.fired()) {
                List<Map<String, Object>> actions = new ArrayList<>();
                for (var a : rule.actions()) {
                    Map<String, Object> am = new LinkedHashMap<>();
                    am.put("variable", a.variable() != null ? a.variable().techName() : null);
                    am.put("value", RuleEvaluator.renderActionValue(a.value()));
                    actions.add(am);
                }
                row.put("actions", actions);
            }
            traceRows.add(row);
        }

        String source = fromRegisteredEvent
                ? (hasCustom ? "registered_event+overrides" : "registered_event")
                : (hasRecord && hasCustom ? "record+overrides" : hasRecord ? "record" : "custom");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("side", side.label());
        out.put("source", source);
        out.put("wantedVariables", List.copyOf(wanted));
        out.put("inputs", resolvedInputs);
        out.put("outputs", outcome.outputs());
        out.put("scores", outcome.scores());
        out.put("decidedBy", decidedBy);
        out.put("totalRules", side.rules().size());
        out.put("firedCount", firedCount);
        out.put("shadowedCount", shadowedCount);
        out.put("rules", traceRows);
        return out;
    }

    /**
     * Replays recent records from the template's configured event dataset (bound via
     * {@code rule-manager-events}) and compares candidate vs baseline outcomes.
     */
    @Transactional
    public Map<String, Object> replay(ReplayRequest req) {
        if (req == null || req.ruleSetId() == null) {
            throw new IllegalArgumentException("Replay request with ruleSetId is required.");
        }
        EvaluationSide candidate = ruleSets.resolveEvaluationSide(
                req.ruleSetId(), req.candidatePublicationId(), req.candidateDraftId());
        EvaluationSide baseline = req.baselinePublicationId() != null
                ? ruleSets.resolveEvaluationSide(req.ruleSetId(), req.baselinePublicationId(), null)
                : null;

        int rawLimit = req.limit() == null ? 500 : req.limit();
        int limit = Math.max(1, Math.min(rawLimit <= 0 ? 500 : rawLimit, 5000));
        Set<String> wanted = new LinkedHashSet<>(collectVariables(candidate.rules()));
        if (baseline != null) wanted.addAll(collectVariables(baseline.rules()));

        LoadedEventBatch batch = resolveBatchRecords(
                req.ruleSetId(), wanted, limit, req.sampleEvents(), req.useRegisteredEvents());
        List<Map<String, String>> records = batch.records();

        Map<String, Integer> candidateCounts = new LinkedHashMap<>();
        Map<String, Integer> baselineCounts = new LinkedHashMap<>();
        int changedCount = 0;
        List<Map<String, Object>> sampleChanges = new ArrayList<>();

        for (int i = 0; i < records.size(); i++) {
            Map<String, String> rec = records.get(i);
            var candOut = evaluator.evaluate(candidate.rules(), rec, candidate.scoreBounds(), candidate.lists());
            String candKey = formatOutputs(candOut.outputs());
            candidateCounts.merge(candKey, 1, Integer::sum);

            if (baseline != null) {
                var baseOut = evaluator.evaluate(baseline.rules(), rec, baseline.scoreBounds(), baseline.lists());
                String baseKey = formatOutputs(baseOut.outputs());
                baselineCounts.merge(baseKey, 1, Integer::sum);
                if (!Objects.equals(candKey, baseKey)) {
                    changedCount++;
                    if (sampleChanges.size() < 50) {
                        Map<String, Object> ch = new LinkedHashMap<>();
                        ch.put("index", i);
                        ch.put("baseline", baseOut.outputs());
                        ch.put("candidate", candOut.outputs());
                        ch.put("inputs", rec);
                        sampleChanges.add(ch);
                    }
                }
            }
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("candidateSide", candidate.label());
        summary.put("baselineSide", baseline == null ? null : baseline.label());
        summary.put("source", batch.source());
        summary.put("totalRecords", records.size());
        summary.put("changedCount", changedCount);
        summary.put("candidateOutcomes", candidateCounts);
        summary.put("baselineOutcomes", baselineCounts);
        summary.put("sampleChanges", sampleChanges);

        // Persist run summary
        schema.jdbc().update("""
                INSERT INTO rm_simulation_run (uuid, rule_set_id, kind, label, summary_json, created_by, created_at)
                VALUES (:uuid, :rsId, :kind, :label, :json, :user, :now)
                """,
                new MapSqlParameterSource()
                        .addValue("uuid", UUID.randomUUID().toString())
                        .addValue("rsId", req.ruleSetId())
                        .addValue("kind", baseline == null ? "REPLAY" : "COMPARE")
                        .addValue("label", candidate.label() + (baseline != null ? " vs " + baseline.label() : ""))
                        .addValue("json", CanonicalCodec.toJson(summary))
                        .addValue("user", tenants.currentUser())
                        .addValue("now", Timestamp.from(Instant.now())));
        return summary;
    }

    /**
     * Generic rule hit-rate & dead-rule telemetry over bound event records or caller-supplied sample events.
     */
    public Map<String, Object> telemetry(TelemetryRequest req) {
        if (req == null || req.ruleSetId() == null) {
            throw new IllegalArgumentException("ruleSetId is required.");
        }
        EvaluationSide side = ruleSets.resolveEvaluationSide(req.ruleSetId(), req.publicationId(), req.draftId());
        int rawLimit = req.limit() == null ? 500 : req.limit();
        int limit = Math.max(1, Math.min(rawLimit <= 0 ? 500 : rawLimit, 5000));
        Set<String> wanted = collectVariables(side.rules());

        LoadedEventBatch batch = resolveBatchRecords(
                req.ruleSetId(), wanted, limit, req.sampleEvents(), req.useRegisteredEvents());
        List<Map<String, String>> records = batch.records();
        String source = batch.source();

        int n = side.rules().size();
        int[] fired = new int[n];
        int[] decided = new int[n];
        int[] shadowed = new int[n];

        for (Map<String, String> rec : records) {
            var out = evaluator.evaluate(side.rules(), rec, side.scoreBounds(), side.lists());
            for (var tr : out.traces()) {
                int idx = tr.ordinal();
                if (tr.fired()) fired[idx]++;
                if (tr.actionsApplied()) decided[idx]++;
                if (tr.shadowed()) shadowed[idx]++;
            }
        }

        // Map position -> uuid if draft is currently open so UI can offer 1-click bulk deactivation
        Map<Integer, String> draftUuidsByPos = new LinkedHashMap<>();
        Map<String, Object> ws = ruleSets.getWorkspace(req.ruleSetId());
        @SuppressWarnings("unchecked")
        Map<String, Object> openDraft = (Map<String, Object>) ws.get("draft");
        if (openDraft != null && req.draftId() != null) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> dr = (List<Map<String, Object>>) openDraft.get("rules");
            for (Map<String, Object> r : dr) {
                draftUuidsByPos.put(((Number) r.get("position")).intValue(), String.valueOf(r.get("uuid")));
            }
        }

        int totalEvents = records.size();
        int deadCount = 0;
        int alwaysShadowedCount = 0;
        List<String> deadRuleUuids = new ArrayList<>();
        List<Map<String, Object>> perRule = new ArrayList<>(n);

        for (int i = 0; i < n; i++) {
            CanonicalRule r = side.rules().get(i);
            boolean active = Boolean.TRUE.equals(r.active());
            boolean shadowOnly = Boolean.TRUE.equals(r.shadowOnly());
            boolean dead = active && fired[i] == 0 && totalEvents > 0;
            boolean alwaysShadowed = active && !shadowOnly && fired[i] > 0 && decided[i] == 0 && !r.actions().isEmpty();
            if (dead) {
                deadCount++;
                String u = draftUuidsByPos.get(i + 1);
                if (u != null) deadRuleUuids.add(u);
            }
            if (alwaysShadowed) alwaysShadowedCount++;

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("position", i + 1);
            row.put("uuid", draftUuidsByPos.get(i + 1));
            row.put("ruleNumber", r.number());
            row.put("name", r.name());
            row.put("group", r.group());
            row.put("externalRef", r.externalRef());
            row.put("active", active);
            row.put("shadowOnly", shadowOnly);
            row.put("firedCount", fired[i]);
            row.put("decidedCount", decided[i]);
            row.put("shadowedCount", shadowed[i]);
            row.put("hitRatePct", totalEvents == 0 ? 0.0 : Math.round((fired[i] * 1000.0) / totalEvents) / 10.0);
            row.put("shadowedPct", fired[i] == 0 ? 0.0 : Math.round((shadowed[i] * 1000.0) / fired[i]) / 10.0);
            row.put("dead", dead);
            row.put("alwaysShadowed", alwaysShadowed);
            perRule.add(row);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("side", side.label());
        result.put("source", source);
        result.put("eventsEvaluated", totalEvents);
        result.put("totalRules", n);
        result.put("deadRulesCount", deadCount);
        result.put("alwaysShadowedCount", alwaysShadowedCount);
        result.put("deadRuleUuids", deadRuleUuids);
        result.put("rules", perRule);
        return result;
    }

    public List<Map<String, Object>> listRuns(long ruleSetId, int limit) {
        ruleSets.loadAccessibleRuleSet(ruleSetId);
        int safe = Math.max(1, Math.min(limit <= 0 ? 25 : limit, 200));
        return schema.jdbc().queryForList("""
                SELECT id, uuid, kind, label, summary_json, created_by, created_at
                  FROM rm_simulation_run
                 WHERE rule_set_id = :rsId
                 ORDER BY created_at DESC, id DESC
                 FETCH FIRST %d ROWS ONLY
                """.formatted(safe), new MapSqlParameterSource("rsId", ruleSetId));
    }

    // -------------------------------------------------------------- Test Cases

    public List<Map<String, Object>> listTestCases(long ruleSetId) {
        ruleSets.loadAccessibleRuleSet(ruleSetId);
        List<Map<String, Object>> rows = schema.jdbc().queryForList("""
                SELECT id, uuid, name, description, inputs_json, expected_variable, expected_value,
                       created_by, created_at
                  FROM rm_test_case
                 WHERE rule_set_id = :rsId
                 ORDER BY id
                """, new MapSqlParameterSource("rsId", ruleSetId));
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            out.add(toTestCase(r));
        }
        return out;
    }

    @Transactional
    public Map<String, Object> createTestCase(long ruleSetId, CreateTestCaseRequest req) {
        ruleSets.loadAccessibleRuleSet(ruleSetId);
        if (req == null || req.name() == null || req.name().isBlank()) {
            throw new IllegalArgumentException("Test case name is required.");
        }
        if (req.expectedVariable() == null || req.expectedVariable().isBlank()
                || req.expectedValue() == null || req.expectedValue().isBlank()) {
            throw new IllegalArgumentException("Expected output variable and expected value are required.");
        }
        String uuid = UUID.randomUUID().toString();
        Map<String, String> inputs = req.inputs() == null ? Map.of() : req.inputs();
        KeyHolder kh = new GeneratedKeyHolder();
        schema.jdbc().update("""
                INSERT INTO rm_test_case
                    (uuid, rule_set_id, name, description, inputs_json, expected_variable, expected_value,
                     created_by, created_at)
                VALUES
                    (:uuid, :rsId, :name, :desc, :inputs, :expVar, :expVal, :user, :now)
                """,
                new MapSqlParameterSource()
                        .addValue("uuid", uuid)
                        .addValue("rsId", ruleSetId)
                        .addValue("name", req.name().trim())
                        .addValue("desc", req.description() == null || req.description().isBlank() ? null : req.description().trim())
                        .addValue("inputs", CanonicalCodec.toJson(inputs))
                        .addValue("expVar", req.expectedVariable().trim().toUpperCase(Locale.ROOT))
                        .addValue("expVal", req.expectedValue().trim())
                        .addValue("user", tenants.currentUser())
                        .addValue("now", Timestamp.from(Instant.now())),
                kh, new String[]{"id"});
        return listTestCases(ruleSetId).stream()
                .filter(tc -> uuid.equals(tc.get("uuid")))
                .findFirst().orElseThrow();
    }

    @Transactional
    public void deleteTestCase(long ruleSetId, String uuid) {
        ruleSets.loadAccessibleRuleSet(ruleSetId);
        int deleted = schema.jdbc().update(
                "DELETE FROM rm_test_case WHERE rule_set_id = :rsId AND uuid = :uuid",
                new MapSqlParameterSource("rsId", ruleSetId).addValue("uuid", uuid));
        if (deleted == 0) {
            throw new NoSuchElementException("Test case '" + uuid + "' not found.");
        }
    }

    public Map<String, Object> runTestCases(long ruleSetId, Long publicationId, Long draftId) {
        EvaluationSide side = ruleSets.resolveEvaluationSide(ruleSetId, publicationId, draftId);
        List<Map<String, Object>> cases = listTestCases(ruleSetId);
        int passed = 0;
        int failed = 0;
        List<Map<String, Object>> results = new ArrayList<>(cases.size());

        for (Map<String, Object> tc : cases) {
            @SuppressWarnings("unchecked")
            Map<String, String> inputs = (Map<String, String>) tc.get("inputs");
            String expVar = String.valueOf(tc.get("expectedVariable")).toUpperCase(Locale.ROOT);
            String expVal = String.valueOf(tc.get("expectedValue"));

            var outcome = evaluator.evaluate(side.rules(), inputs, side.scoreBounds(), side.lists());
            String actualVal = outcome.outputs().get(expVar);
            boolean ok = actualVal != null && actualVal.equalsIgnoreCase(expVal);
            if (ok) passed++;
            else failed++;

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("uuid", tc.get("uuid"));
            row.put("name", tc.get("name"));
            row.put("expectedVariable", expVar);
            row.put("expectedValue", expVal);
            row.put("actualValue", actualVal);
            row.put("passed", ok);
            if (outcome.decidingOrdinal() != null) {
                var rule = side.rules().get(outcome.decidingOrdinal());
                row.put("decidingRule", rule.name());
            }
            results.add(row);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("side", side.label());
        out.put("total", cases.size());
        out.put("passed", passed);
        out.put("failed", failed);
        out.put("results", results);
        return out;
    }

    // --------------------------------------------------- Registered Sample Events

    public List<Map<String, Object>> listSampleEvents(long ruleSetId, String search) {
        ruleSets.loadAccessibleRuleSet(ruleSetId);
        List<Map<String, Object>> rows = schema.jdbc().queryForList("""
                SELECT id, uuid, rule_set_id, tenant_id, external_id, label, description,
                       tags_json, payload_json, expected_variable, expected_value,
                       created_by, created_at, updated_at
                  FROM rm_sample_event
                 WHERE rule_set_id = :rsId
                 ORDER BY updated_at DESC, id DESC
                """, new MapSqlParameterSource("rsId", ruleSetId));
        String needle = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            if (!needle.isEmpty()) {
                String hay = (str(r.get("external_id")) + " " + str(r.get("label")) + " "
                        + str(r.get("description")) + " " + str(r.get("tags_json")) + " "
                        + str(r.get("payload_json"))).toLowerCase(Locale.ROOT);
                if (!hay.contains(needle)) continue;
            }
            out.add(toSampleEvent(r));
        }
        return out;
    }

    @Transactional
    public Map<String, Object> upsertSampleEvent(long ruleSetId, SampleEventRequest req) {
        Map<String, Object> rs = ruleSets.loadAccessibleRuleSet(ruleSetId);
        if (req == null || req.payload() == null || req.payload().isEmpty()) {
            throw new IllegalArgumentException("Sample event payload with at least one field is required.");
        }
        Map<String, String> normalizedPayload = normalizePayload(req.payload());
        if (normalizedPayload.isEmpty()) {
            throw new IllegalArgumentException("Sample event payload must contain at least one non-empty field key.");
        }
        String extId = trimOrNull(req.externalId());
        String label = trimOrNull(req.label());
        if (label == null) {
            label = extId != null ? extId : "Sample event";
        }
        String desc = trimOrNull(req.description());
        List<String> cleanTags = req.tags() == null ? List.of() : req.tags().stream()
                .filter(t -> t != null && !t.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        String tagsJson = cleanTags.isEmpty() ? null : CanonicalCodec.toJson(cleanTags);
        String payloadJson = CanonicalCodec.toJson(normalizedPayload);
        String expVar = trimOrNull(req.expectedVariable());
        if (expVar != null) expVar = expVar.toUpperCase(Locale.ROOT);
        String expVal = trimOrNull(req.expectedValue());
        String tenantId = (String) rs.get("tenant_id");
        Timestamp now = Timestamp.from(Instant.now());

        if (extId != null) {
            List<Map<String, Object>> existing = schema.jdbc().queryForList("""
                    SELECT id, uuid FROM rm_sample_event
                     WHERE rule_set_id = :rsId AND external_id = :extId
                    """, new MapSqlParameterSource("rsId", ruleSetId).addValue("extId", extId));
            if (!existing.isEmpty()) {
                long id = ((Number) existing.get(0).get("id")).longValue();
                schema.jdbc().update("""
                        UPDATE rm_sample_event
                           SET label = :label, description = :desc, tags_json = :tags,
                               payload_json = :payload, expected_variable = :expVar,
                               expected_value = :expVal, updated_at = :now
                         WHERE id = :id
                        """,
                        new MapSqlParameterSource()
                                .addValue("id", id)
                                .addValue("label", label)
                                .addValue("desc", desc)
                                .addValue("tags", tagsJson)
                                .addValue("payload", payloadJson)
                                .addValue("expVar", expVar)
                                .addValue("expVal", expVal)
                                .addValue("now", now));
                Map<String, Object> updated = loadSampleEventById(id);
                updated.put("upserted", "UPDATED");
                return updated;
            }
        }

        String uuid = UUID.randomUUID().toString();
        KeyHolder kh = new GeneratedKeyHolder();
        schema.jdbc().update("""
                INSERT INTO rm_sample_event
                    (uuid, rule_set_id, tenant_id, external_id, label, description, tags_json,
                     payload_json, expected_variable, expected_value, created_by, created_at, updated_at)
                VALUES
                    (:uuid, :rsId, :tenantId, :extId, :label, :desc, :tags,
                     :payload, :expVar, :expVal, :user, :now, :now)
                """,
                new MapSqlParameterSource()
                        .addValue("uuid", uuid)
                        .addValue("rsId", ruleSetId)
                        .addValue("tenantId", tenantId)
                        .addValue("extId", extId)
                        .addValue("label", label)
                        .addValue("desc", desc)
                        .addValue("tags", tagsJson)
                        .addValue("payload", payloadJson)
                        .addValue("expVar", expVar)
                        .addValue("expVal", expVal)
                        .addValue("user", tenants.currentUser())
                        .addValue("now", now),
                kh, new String[]{"id"});
        Number key = kh.getKey();
        if (key == null) throw new IllegalStateException("Failed to create sample event.");
        Map<String, Object> created = loadSampleEventById(key.longValue());
        created.put("upserted", "CREATED");
        return created;
    }

    @Transactional
    public Map<String, Object> upsertSampleEventsBatch(long ruleSetId, List<SampleEventRequest> items) {
        ruleSets.loadAccessibleRuleSet(ruleSetId);
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("Provide at least one sample event in the batch.");
        }
        if (items.size() > 500) {
            throw new IllegalArgumentException("Batch size cannot exceed 500 sample events per request.");
        }
        int created = 0;
        int updated = 0;
        List<Map<String, Object>> saved = new ArrayList<>(items.size());
        for (SampleEventRequest item : items) {
            Map<String, Object> res = upsertSampleEvent(ruleSetId, item);
            if ("UPDATED".equals(res.get("upserted"))) updated++;
            else created++;
            saved.add(res);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("created", created);
        out.put("updated", updated);
        out.put("total", saved.size());
        out.put("events", saved);
        return out;
    }

    @Transactional
    public void deleteSampleEvent(long ruleSetId, String uuidOrExternalId) {
        ruleSets.loadAccessibleRuleSet(ruleSetId);
        int deleted = schema.jdbc().update(
                "DELETE FROM rm_sample_event WHERE rule_set_id = :rsId AND (uuid = :key OR external_id = :key)",
                new MapSqlParameterSource("rsId", ruleSetId).addValue("key", uuidOrExternalId));
        if (deleted == 0) {
            throw new NoSuchElementException("Sample event '" + uuidOrExternalId + "' not found.");
        }
    }

    private Map<String, Object> loadSampleEventById(long id) {
        List<Map<String, Object>> rows = schema.jdbc().queryForList("""
                SELECT id, uuid, rule_set_id, tenant_id, external_id, label, description,
                       tags_json, payload_json, expected_variable, expected_value,
                       created_by, created_at, updated_at
                  FROM rm_sample_event
                 WHERE id = :id
                """, new MapSqlParameterSource("id", id));
        if (rows.isEmpty()) throw new NoSuchElementException("Sample event " + id + " not found.");
        return toSampleEvent(rows.get(0));
    }

    private Map<String, String> findRegisteredSampleEventPayload(long ruleSetId, String key) {
        List<String> payloads = schema.jdbc().queryForList("""
                SELECT payload_json FROM rm_sample_event
                 WHERE rule_set_id = :rsId AND (external_id = :key OR uuid = :key)
                 FETCH FIRST 1 ROWS ONLY
                """, new MapSqlParameterSource("rsId", ruleSetId).addValue("key", key), String.class);
        if (payloads.isEmpty()) return null;
        return normalizePayload(CanonicalCodec.readStringMap(payloads.get(0)));
    }

    private List<Map<String, String>> loadRegisteredSamplePayloads(long ruleSetId, int limit) {
        List<String> payloads = schema.jdbc().queryForList("""
                SELECT payload_json FROM rm_sample_event
                 WHERE rule_set_id = :rsId
                 ORDER BY updated_at DESC, id DESC
                 FETCH FIRST %d ROWS ONLY
                """.formatted(Math.max(1, Math.min(limit, 5000))),
                new MapSqlParameterSource("rsId", ruleSetId), String.class);
        List<Map<String, String>> out = new ArrayList<>(payloads.size());
        for (String p : payloads) {
            out.add(normalizePayload(CanonicalCodec.readStringMap(p)));
        }
        return out;
    }

    // ------------------------------------------------------ Optional Event DS

    private record LoadedEventBatch(List<Map<String, String>> records, String source) {}

    private LoadedEventBatch resolveBatchRecords(long ruleSetId,
                                                 Set<String> wanted,
                                                 int limit,
                                                 List<Map<String, String>> inlineEvents,
                                                 Boolean useRegisteredEvents) {
        if (inlineEvents != null && !inlineEvents.isEmpty()) {
            List<Map<String, String>> records = new ArrayList<>(Math.min(limit, inlineEvents.size()));
            for (int i = 0; i < Math.min(limit, inlineEvents.size()); i++) {
                records.add(normalizePayload(inlineEvents.get(i)));
            }
            return new LoadedEventBatch(records, "sample_events");
        }
        if (Boolean.TRUE.equals(useRegisteredEvents)) {
            List<Map<String, String>> reg = loadRegisteredSamplePayloads(ruleSetId, limit);
            if (reg.isEmpty()) {
                throw new IllegalArgumentException(
                        "No registered sample events exist for this rule set yet. Register events via API or Save current inputs.");
            }
            return new LoadedEventBatch(reg, "registered_events");
        }
        try {
            return new LoadedEventBatch(loadRecentEventRecords(ruleSetId, wanted, limit), "event_dataset");
        } catch (RuntimeException dsError) {
            List<Map<String, String>> fallback = loadRegisteredSamplePayloads(ruleSetId, limit);
            if (!fallback.isEmpty()) {
                return new LoadedEventBatch(fallback, "registered_events");
            }
            throw dsError;
        }
    }

    private Map<String, String> loadEventRecord(long ruleSetId, String recordId, Set<String> wanted) {
        Map<String, Object> rs = ruleSets.loadAccessibleRuleSet(ruleSetId);
        if (dataSources == null) {
            throw new IllegalStateException("Event data source service is not available.");
        }
        var binding = resolveEventBinding(rs);
        String customByIdSql = (String) rs.get("event_by_id_query");
        if (customByIdSql != null && !customByIdSql.isBlank()) {
            Map<String, Object> params = TemplateService.buildSqlParameters(
                    (String) rs.get("query_params_json"),
                    null,
                    (String) rs.get("tenant_id"),
                    recordId,
                    1);
            List<Map<String, Object>> rows = binding.tenantScoped().rows(customByIdSql, params);
            if (rows.isEmpty()) {
                throw new NoSuchElementException("Record '" + recordId + "' was not found by the template's eventByIdQuery.");
            }
            return toStringRow(rows.get(0));
        }

        String table = requireSafeIdent((String) rs.get("event_table"), "eventTable");
        String idCol = requireSafeIdent((String) rs.get("event_id_column"), "eventIdColumn");
        String cols = wanted.isEmpty() ? "*" : String.join(", ", wanted);
        List<Map<String, Object>> rows = binding.tenantScoped().rows(
                "SELECT " + cols + " FROM " + table + " WHERE " + idCol + " = :id",
                Map.of("id", recordId));
        if (rows.isEmpty()) {
            throw new NoSuchElementException("Record '" + recordId + "' was not found in " + table + ".");
        }
        return toStringRow(rows.get(0));
    }

    private List<Map<String, String>> loadRecentEventRecords(long ruleSetId, Set<String> wanted, int limit) {
        Map<String, Object> rs = ruleSets.loadAccessibleRuleSet(ruleSetId);
        if (dataSources == null) {
            throw new IllegalStateException("Event data source service is not available.");
        }
        var binding = resolveEventBinding(rs);
        String customEventSql = (String) rs.get("event_query");
        if (customEventSql != null && !customEventSql.isBlank()) {
            Map<String, Object> params = TemplateService.buildSqlParameters(
                    (String) rs.get("query_params_json"),
                    null,
                    (String) rs.get("tenant_id"),
                    null,
                    limit);
            List<Map<String, Object>> rows = binding.tenantScoped().rows(customEventSql, params);
            List<Map<String, String>> out = new ArrayList<>(Math.min(limit, rows.size()));
            for (int i = 0; i < Math.min(limit, rows.size()); i++) {
                out.add(toStringRow(rows.get(i)));
            }
            return out;
        }

        String table = requireSafeIdent((String) rs.get("event_table"), "eventTable");
        String timeCol = (String) rs.get("event_time_column");
        String cols = wanted.isEmpty() ? "*" : String.join(", ", wanted);
        String orderBy = (timeCol != null && !timeCol.isBlank())
                ? " ORDER BY " + requireSafeIdent(timeCol, "eventTimeColumn") + " DESC"
                : "";
        List<Map<String, Object>> rows = binding.tenantScoped().rows(
                "SELECT " + cols + " FROM " + table + orderBy + " FETCH FIRST " + limit + " ROWS ONLY",
                Map.of());
        List<Map<String, String>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            out.add(toStringRow(r));
        }
        return out;
    }

    private ai.octryx.capisco.moduleapi.ModuleDataSourceBinding resolveEventBinding(Map<String, Object> rs) {
        String dsKey = (String) rs.get("datasource_key");
        String targetNeed = RuleManagerModule.COLUMN_DATA.equals(dsKey)
                ? RuleManagerModule.COLUMN_DATA
                : RuleManagerModule.EVENT_DATA;
        return dataSources.find(targetNeed)
                .or(() -> dataSources.find(RuleManagerModule.EVENT_DATA.equals(targetNeed)
                        ? RuleManagerModule.COLUMN_DATA : RuleManagerModule.EVENT_DATA))
                .orElseGet(() -> dataSources.require(targetNeed));
    }

    private static Map<String, String> normalizePayload(Map<String, String> raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw != null) {
            raw.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null) {
                    out.put(k.trim().toUpperCase(Locale.ROOT), v);
                }
            });
        }
        return out;
    }

    private static Map<String, Object> toSampleEvent(Map<String, Object> r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", ((Number) r.get("id")).longValue());
        out.put("uuid", r.get("uuid"));
        out.put("ruleSetId", ((Number) r.get("rule_set_id")).longValue());
        out.put("tenantId", r.get("tenant_id"));
        out.put("externalId", r.get("external_id"));
        out.put("label", r.get("label"));
        out.put("description", r.get("description"));
        out.put("tags", readStringList((String) r.get("tags_json")));
        out.put("payload", CanonicalCodec.readStringMap((String) r.get("payload_json")));
        out.put("expectedVariable", r.get("expected_variable"));
        out.put("expectedValue", r.get("expected_value"));
        out.put("createdBy", r.get("created_by"));
        out.put("createdAt", r.get("created_at"));
        out.put("updatedAt", r.get("updated_at"));
        return out;
    }

    private static List<String> readStringList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return CanonicalCodec.mapper().readValue(json,
                    CanonicalCodec.mapper().getTypeFactory().constructCollectionType(List.class, String.class));
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String trimOrNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static String requireSafeIdent(String ident, String fieldName) {
        if (ident == null || ident.isBlank() || !SQL_IDENT.matcher(ident.trim()).matches()) {
            throw new IllegalArgumentException(
                    "Template must configure a valid " + fieldName + " before reading from the event dataset.");
        }
        return ident.trim();
    }

    private static Map<String, String> toStringRow(Map<String, Object> row) {
        Map<String, String> out = new LinkedHashMap<>();
        row.forEach((k, v) -> {
            if (k != null && v != null) {
                out.put(k.toUpperCase(Locale.ROOT), String.valueOf(v));
            }
        });
        return out;
    }

    private static Set<String> collectVariables(List<CanonicalRule> rules) {
        Set<String> vars = new LinkedHashSet<>();
        for (CanonicalRule r : rules) {
            for (var c : r.conditions()) {
                if (c.variable() != null && c.variable().techName() != null && !c.variable().techName().isBlank()) {
                    vars.add(c.variable().techName().trim().toUpperCase(Locale.ROOT));
                }
            }
        }
        return vars;
    }

    private static String formatOutputs(Map<String, String> outputs) {
        if (outputs == null || outputs.isEmpty()) return "(no match)";
        if (outputs.size() == 1) return outputs.values().iterator().next();
        return outputs.toString();
    }

    private static Map<String, Object> toTestCase(Map<String, Object> r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", ((Number) r.get("id")).longValue());
        out.put("uuid", r.get("uuid"));
        out.put("name", r.get("name"));
        out.put("description", r.get("description"));
        out.put("inputs", CanonicalCodec.readStringMap((String) r.get("inputs_json")));
        out.put("expectedVariable", r.get("expected_variable"));
        out.put("expectedValue", r.get("expected_value"));
        out.put("createdBy", r.get("created_by"));
        out.put("createdAt", r.get("created_at"));
        return out;
    }
}
