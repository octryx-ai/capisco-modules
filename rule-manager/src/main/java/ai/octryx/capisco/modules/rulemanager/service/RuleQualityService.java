package ai.octryx.capisco.modules.rulemanager.service;

import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalCodec;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalCodec.PublishedRuleEntry;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.CanonicalCondition;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.EntryValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.ListRefValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.TextValue;
import ai.octryx.capisco.modules.rulemanager.canonical.RuleValidation;
import ai.octryx.capisco.modules.rulemanager.engine.ListPatternMatcher;
import ai.octryx.capisco.modules.rulemanager.engine.RuleQualityAnalyzer;
import ai.octryx.capisco.modules.rulemanager.engine.RuleQualityAnalyzer.QualityReport;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.SaveRuleRequest;
import ai.octryx.capisco.modules.rulemanager.service.ValueListService.CreateListRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Runs static quality analysis on a rule set and performs safe 1-click rule merges inside a draft.
 */
@Service
public class RuleQualityService {

    private final RuleSetService ruleSets;
    private final ValueListService valueLists;

    public RuleQualityService(RuleSetService ruleSets, ValueListService valueLists) {
        this.ruleSets = ruleSets;
        this.valueLists = valueLists;
    }

    public record MergeRulesRequest(
            List<String> ruleUuids,
            String mergedName,
            Boolean createList,
            String listName) {}

    public record CleanFamilyRequest(
            List<String> ruleUuids,
            String entityVariable,
            String thresholdVariable,
            Boolean removeOverlaps,
            Boolean promoteToLists) {}

    public record CleanSweepRequest(
            Boolean cleanHygiene,
            Boolean extractOversized,
            Boolean deactivateShadowedAfterFallback) {}

    public record ImportedList(
            Long id,
            String name,
            String description,
            String matchMode,
            List<String> values) {}

    public record ImportRequest(
            List<CanonicalRule> rules,
            Boolean autoExtractOversized,
            Boolean replaceExisting,
            List<ImportedList> lists) {
        public ImportRequest(List<CanonicalRule> rules, Boolean autoExtractOversized, Boolean replaceExisting) {
            this(rules, autoExtractOversized, replaceExisting, null);
        }
    }

    @SuppressWarnings("unchecked")
    public QualityReport analyze(long ruleSetId) {
        Map<String, Object> ws = ruleSets.getWorkspace(ruleSetId);
        List<PublishedRuleEntry> entries = new ArrayList<>();

        Map<String, Object> draft = (Map<String, Object>) ws.get("draft");
        if (draft != null) {
            List<Map<String, Object>> rows = (List<Map<String, Object>>) draft.get("rules");
            for (Map<String, Object> r : rows) {
                entries.add(new PublishedRuleEntry(
                        (String) r.get("uuid"),
                        ((Number) r.get("position")).intValue(),
                        (String) r.get("ruleHash"),
                        (CanonicalRule) r.get("rule")));
            }
        } else {
            Map<String, Object> activePub = (Map<String, Object>) ws.get("activePublication");
            if (activePub != null) {
                entries.addAll((List<PublishedRuleEntry>) activePub.get("rules"));
            }
        }
        return RuleQualityAnalyzer.analyze(entries);
    }

    /**
     * Merges a group of compatible rules into the earliest rule inside the open draft.
     * Automatically creates a Managed Value List when requested or when combined values exceed 256.
     */
    @Transactional
    @SuppressWarnings("unchecked")
    public Map<String, Object> mergeInDraft(long ruleSetId, MergeRulesRequest req) {
        if (req == null || req.ruleUuids() == null || req.ruleUuids().size() < 2) {
            throw new IllegalArgumentException("Select at least 2 compatible rules to merge.");
        }
        Map<String, Object> rs = ruleSets.loadAccessibleRuleSet(ruleSetId);
        String tenantId = (String) rs.get("tenant_id");
        Map<String, Object> draft = ruleSets.openOrGetDraft(ruleSetId);

        List<Map<String, Object>> draftRules = (List<Map<String, Object>>) draft.get("rules");
        Set<String> wanted = new LinkedHashSet<>(req.ruleUuids());
        List<Map<String, Object>> selected = draftRules.stream()
                .filter(r -> wanted.contains(r.get("uuid")))
                .toList();
        if (selected.size() < 2) {
            throw new IllegalArgumentException("At least 2 requested rules must exist in the draft.");
        }

        CanonicalRule baseRule = (CanonicalRule) selected.get(0).get("rule");
        String expectedOutcome = RuleQualityAnalyzer.outcomeSignature(baseRule);
        for (int i = 1; i < selected.size(); i++) {
            CanonicalRule other = (CanonicalRule) selected.get(i).get("rule");
            if (!expectedOutcome.equals(RuleQualityAnalyzer.outcomeSignature(other))) {
                throw new IllegalArgumentException("Only rules with identical actions and scores can be merged.");
            }
        }

        int varyingIdx = findVaryingConditionIndex(selected);
        if (varyingIdx < 0) {
            throw new IllegalArgumentException(
                    "Selected rules do not share identical fixed conditions with one combinable variable.");
        }

        CanonicalCondition baseCond = baseRule.conditions().get(varyingIdx);
        String varName = baseCond.variable().techName();
        boolean isText = baseCond.value() instanceof TextValue;

        Set<String> combined = new LinkedHashSet<>();
        Map<String, EntryValue.Entry> combinedEntries = new LinkedHashMap<>();
        boolean hasWildcards = false;

        for (Map<String, Object> row : selected) {
            CanonicalRule r = (CanonicalRule) row.get("rule");
            CanonicalCondition c = findMatchingCondition(r, varName, baseCond.operator());
            if (c.value() instanceof TextValue tv) {
                for (String s : tv.values()) {
                    if (s == null || s.isBlank()) continue;
                    String trimmed = s.trim();
                    combined.add(trimmed);
                    if (ListPatternMatcher.hasUnescapedWildcard(trimmed)) hasWildcards = true;
                }
            } else if (c.value() instanceof EntryValue ev) {
                for (var entry : ev.entries()) {
                    if (entry.techValue() != null) {
                        combinedEntries.putIfAbsent(entry.techValue().toLowerCase(Locale.ROOT), entry);
                    }
                }
            }
        }

        boolean promoteToList = isText && (Boolean.TRUE.equals(req.createList())
                || combined.size() > RuleValidation.MAX_VALUES_PER_CONDITION);

        CanonicalCondition mergedCondition;
        Long createdListId = null;
        if (promoteToList) {
            String mode = hasWildcards ? ListPatternMatcher.WILDCARD : ListPatternMatcher.EXACT_IGNORE_CASE;
            String lname = req.listName() != null && !req.listName().isBlank()
                    ? req.listName().trim() : varName + " Consolidated List";
            Map<String, Object> created = valueLists.create(new CreateListRequest(
                    tenantId, lname, "Consolidated from " + selected.size() + " rules",
                    mode, null, null, List.copyOf(combined), null));
            createdListId = ((Number) created.get("id")).longValue();
            mergedCondition = new CanonicalCondition(
                    baseCond.variable(), "IN_LIST", baseCond.matchesWhenAbsent(),
                    new ListRefValue(createdListId, lname));
        } else if (isText) {
            mergedCondition = new CanonicalCondition(
                    baseCond.variable(), baseCond.operator(), baseCond.matchesWhenAbsent(),
                    new TextValue(List.copyOf(combined)));
        } else {
            EntryValue baseEv = (EntryValue) baseCond.value();
            mergedCondition = new CanonicalCondition(
                    baseCond.variable(), baseCond.operator(), baseCond.matchesWhenAbsent(),
                    new EntryValue(baseEv.option(), List.copyOf(combinedEntries.values())));
        }

        List<CanonicalCondition> newConds = new ArrayList<>(baseRule.conditions());
        newConds.set(varyingIdx, mergedCondition);
        String newName = req.mergedName() != null && !req.mergedName().isBlank()
                ? req.mergedName().trim() : baseRule.name();

        CanonicalRule mergedRule = new CanonicalRule(
                newName, baseRule.description(), baseRule.number(),
                baseRule.active(), baseRule.defaultRule(), baseRule.pinned(),
                newConds, baseRule.actions(), baseRule.scores(),
                baseRule.reviewBy(), baseRule.group(), baseRule.shadowOnly(), baseRule.externalRef());

        String targetUuid = (String) selected.get(0).get("uuid");
        Integer targetVersion = ((Number) selected.get(0).get("version")).intValue();
        ruleSets.updateRule(ruleSetId, targetUuid, new SaveRuleRequest(mergedRule, targetVersion, null));

        for (int i = 1; i < selected.size(); i++) {
            ruleSets.deleteRule(ruleSetId, (String) selected.get(i).get("uuid"));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("mergedRuleUuid", targetUuid);
        result.put("rulesRemoved", selected.size() - 1);
        result.put("createdListId", createdListId);
        result.put("quality", analyze(ruleSetId));
        return result;
    }

    /**
     * Cleans a threshold-tiered rule family inside the open draft: removes values in narrower
     * tiers already covered by broader tiers and optionally promotes each tier's inline values
     * into cleanly named Managed Lists linked via {@code IN_LIST}.
     */
    @Transactional
    @SuppressWarnings("unchecked")
    public Map<String, Object> cleanFamilyInDraft(long ruleSetId, CleanFamilyRequest req) {
        if (req == null || req.ruleUuids() == null || req.ruleUuids().size() < 2
                || req.entityVariable() == null || req.entityVariable().isBlank()
                || req.thresholdVariable() == null || req.thresholdVariable().isBlank()) {
            throw new IllegalArgumentException("Provide at least 2 ruleUuids, entityVariable, and thresholdVariable.");
        }
        Map<String, Object> rs = ruleSets.loadAccessibleRuleSet(ruleSetId);
        String tenantId = (String) rs.get("tenant_id");
        Map<String, Object> draft = ruleSets.openOrGetDraft(ruleSetId);
        List<Map<String, Object>> draftRules = (List<Map<String, Object>>) draft.get("rules");

        Set<String> wanted = new LinkedHashSet<>(req.ruleUuids());
        List<Map<String, Object>> selected = new ArrayList<>(draftRules.stream()
                .filter(r -> wanted.contains(r.get("uuid")))
                .toList());
        if (selected.size() < 2) {
            throw new IllegalArgumentException("At least 2 family rules must exist in the draft.");
        }

        String entityVar = req.entityVariable().trim();
        String threshVar = req.thresholdVariable().trim();

        // Sort broadest ("any") -> narrowest (ascending threshold)
        selected.sort((a, b) -> {
            java.math.BigDecimal ta = thresholdOf((CanonicalRule) a.get("rule"), threshVar);
            java.math.BigDecimal tb = thresholdOf((CanonicalRule) b.get("rule"), threshVar);
            if (ta == null && tb == null) return 0;
            if (ta == null) return -1;
            if (tb == null) return 1;
            return ta.compareTo(tb);
        });

        boolean removeOverlaps = !Boolean.FALSE.equals(req.removeOverlaps());
        boolean promoteToLists = Boolean.TRUE.equals(req.promoteToLists());
        Set<String> covered = new LinkedHashSet<>();
        int overlapsRemoved = 0;
        int rulesUpdated = 0;
        List<Long> createdListIds = new ArrayList<>();

        for (Map<String, Object> row : selected) {
            CanonicalRule rule = (CanonicalRule) row.get("rule");
            int entityIdx = -1;
            for (int i = 0; i < rule.conditions().size(); i++) {
                var c = rule.conditions().get(i);
                if (c.variable() != null && entityVar.equalsIgnoreCase(c.variable().techName())) {
                    entityIdx = i;
                    break;
                }
            }
            if (entityIdx < 0) continue;
            CanonicalCondition entityCond = rule.conditions().get(entityIdx);
            if (!(entityCond.value() instanceof TextValue tv)) continue;

            List<String> kept = new ArrayList<>();
            Set<String> localSeen = new LinkedHashSet<>();
            boolean hasWildcards = false;
            for (String raw : tv.values()) {
                if (raw == null || raw.isBlank()) continue;
                String trimmed = raw.trim();
                String norm = trimmed.toLowerCase(Locale.ROOT);
                if (!localSeen.add(norm)) {
                    overlapsRemoved++;
                    continue;
                }
                if (removeOverlaps && covered.contains(norm)) {
                    overlapsRemoved++;
                    continue;
                }
                kept.add(trimmed);
                if (ListPatternMatcher.hasUnescapedWildcard(trimmed)) hasWildcards = true;
            }
            localSeen.forEach(covered::add);

            boolean changed = kept.size() != tv.values().size();
            CanonicalCondition nextCond = entityCond;
            if (promoteToLists && !kept.isEmpty()) {
                java.math.BigDecimal th = thresholdOf(rule, threshVar);
                String tierTag = th == null ? "any" : "> " + th.stripTrailingZeros().toPlainString();
                String listName = entityVar + " (" + threshVar + " " + tierTag + ")";
                String mode = hasWildcards ? ListPatternMatcher.WILDCARD : ListPatternMatcher.EXACT_IGNORE_CASE;
                Map<String, Object> created = valueLists.create(new CreateListRequest(
                        tenantId, listName, "Tiered family list for " + rule.name(),
                        mode, null, null, kept, null));
                long lid = ((Number) created.get("id")).longValue();
                createdListIds.add(lid);
                nextCond = new CanonicalCondition(
                        entityCond.variable(), "IN_LIST", entityCond.matchesWhenAbsent(),
                        new ListRefValue(lid, listName));
                changed = true;
            } else if (changed && !kept.isEmpty()) {
                nextCond = new CanonicalCondition(
                        entityCond.variable(), entityCond.operator(), entityCond.matchesWhenAbsent(),
                        new TextValue(kept));
            }

            if (changed) {
                List<CanonicalCondition> newConds = new ArrayList<>(rule.conditions());
                newConds.set(entityIdx, nextCond);
                CanonicalRule updated = new CanonicalRule(
                        rule.name(), rule.description(), rule.number(),
                        rule.active(), rule.defaultRule(), rule.pinned(),
                        newConds, rule.actions(), rule.scores(),
                        rule.reviewBy(), rule.group(), rule.shadowOnly(), rule.externalRef());
                ruleSets.updateRule(ruleSetId, (String) row.get("uuid"),
                        new SaveRuleRequest(updated, ((Number) row.get("version")).intValue(), null));
                rulesUpdated++;
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rulesUpdated", rulesUpdated);
        out.put("overlapsRemoved", overlapsRemoved);
        out.put("createdListIds", createdListIds);
        out.put("quality", analyze(ruleSetId));
        return out;
    }

    /**
     * Executes semantics-preserving bulk cleanups in the open draft:
     * trims/deduplicates inline text values, extracts >256 inline sets into Managed Lists,
     * and deactivates unreachable rules positioned after an active unconditional fallback rule.
     */
    @Transactional
    @SuppressWarnings("unchecked")
    public Map<String, Object> safeCleanSweepInDraft(long ruleSetId, CleanSweepRequest req) {
        boolean doHygiene = req == null || !Boolean.FALSE.equals(req.cleanHygiene());
        boolean doExtract = req == null || !Boolean.FALSE.equals(req.extractOversized());
        boolean doShadowed = req == null || !Boolean.FALSE.equals(req.deactivateShadowedAfterFallback());

        Map<String, Object> rs = ruleSets.loadAccessibleRuleSet(ruleSetId);
        String tenantId = (String) rs.get("tenant_id");
        Map<String, Object> draft = ruleSets.openOrGetDraft(ruleSetId);
        List<Map<String, Object>> draftRules = (List<Map<String, Object>>) draft.get("rules");

        int hygieneCleaned = 0;
        int deactivatedShadowed = 0;
        List<Long> createdListIds = new ArrayList<>();
        boolean seenActiveFallback = false;

        for (Map<String, Object> row : draftRules) {
            CanonicalRule rule = (CanonicalRule) row.get("rule");
            boolean active = Boolean.TRUE.equals(rule.active());
            boolean changed = false;
            boolean nextActive = active;

            if (doShadowed && active && !Boolean.TRUE.equals(rule.shadowOnly()) && seenActiveFallback) {
                nextActive = false;
                deactivatedShadowed++;
                changed = true;
            }
            if (active && !Boolean.TRUE.equals(rule.shadowOnly()) && rule.conditions().isEmpty() && !rule.actions().isEmpty()) {
                seenActiveFallback = true;
            }

            List<CanonicalCondition> nextConds = new ArrayList<>(rule.conditions().size());
            boolean ruleHygieneFixed = false;
            for (CanonicalCondition cond : rule.conditions()) {
                CanonicalCondition cur = cond;
                if (cur.value() instanceof TextValue tv) {
                    List<String> vals = tv.values();
                    if (doHygiene) {
                        List<String> cleaned = deduplicateAndTrim(vals);
                        if (!cleaned.equals(vals) && !cleaned.isEmpty()) {
                            vals = cleaned;
                            cur = new CanonicalCondition(cur.variable(), cur.operator(), cur.matchesWhenAbsent(), new TextValue(vals));
                            ruleHygieneFixed = true;
                            changed = true;
                        }
                    }
                    if (doExtract && vals.size() > RuleValidation.MAX_VALUES_PER_CONDITION) {
                        String opUpper = cur.operator() == null ? "EQUALS" : cur.operator().toUpperCase(Locale.ROOT);
                        if (isListExtractableOperator(opUpper)) {
                            boolean negated = opUpper.startsWith("NOT_");
                            boolean hasWc = vals.stream().anyMatch(ListPatternMatcher::hasUnescapedWildcard);
                            String mode = hasWc ? ListPatternMatcher.WILDCARD : ListPatternMatcher.EXACT_IGNORE_CASE;
                            String varTech = cur.variable() != null && cur.variable().techName() != null
                                    ? cur.variable().techName() : "VALUES";
                            String listName = truncateName(rule.name() + " · " + varTech, 190);
                            Map<String, Object> created = valueLists.create(new CreateListRequest(
                                    tenantId, listName, "Auto-extracted from oversized inline condition",
                                    mode, null, null, vals, null));
                            long lid = ((Number) created.get("id")).longValue();
                            createdListIds.add(lid);
                            cur = new CanonicalCondition(cur.variable(), negated ? "NOT_IN_LIST" : "IN_LIST",
                                    cur.matchesWhenAbsent(), new ListRefValue(lid, listName));
                            changed = true;
                        }
                    }
                }
                nextConds.add(cur);
            }
            if (ruleHygieneFixed) hygieneCleaned++;

            if (changed) {
                CanonicalRule updated = new CanonicalRule(
                        rule.name(), rule.description(), rule.number(),
                        nextActive, rule.defaultRule(), rule.pinned(),
                        nextConds, rule.actions(), rule.scores(),
                        rule.reviewBy(), rule.group(), rule.shadowOnly(), rule.externalRef());
                ruleSets.updateRule(ruleSetId, (String) row.get("uuid"),
                        new SaveRuleRequest(updated, ((Number) row.get("version")).intValue(), null));
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hygieneCleanedRules", hygieneCleaned);
        out.put("deactivatedShadowedRules", deactivatedShadowed);
        out.put("extractedListCount", createdListIds.size());
        out.put("createdListIds", createdListIds);
        out.put("quality", analyze(ruleSetId));
        return out;
    }

    /** Pre-flight validation for importing generic CanonicalRule payloads before mutating a draft. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> previewImport(long ruleSetId, ImportRequest req) {
        Map<String, Object> ws = ruleSets.getWorkspace(ruleSetId);
        List<Map<String, Object>> vars = (List<Map<String, Object>>) ws.get("variables");
        Set<String> allowedVars = new LinkedHashSet<>();
        if (vars != null) {
            for (Map<String, Object> v : vars) {
                Object tn = v.get("techName");
                if (tn != null) allowedVars.add(String.valueOf(tn).toUpperCase(Locale.ROOT));
            }
        }
        List<CanonicalRule> incoming = req == null || req.rules() == null ? List.of() : req.rules();
        boolean autoExtract = req == null || !Boolean.FALSE.equals(req.autoExtractOversized());

        int readyCount = 0;
        int autoExtractableCount = 0;
        Set<String> unknownVars = new LinkedHashSet<>();
        Set<String> unsupportedOps = new LinkedHashSet<>();
        List<Map<String, Object>> issues = new ArrayList<>();

        for (int i = 0; i < incoming.size(); i++) {
            CanonicalRule rule = incoming.get(i);
            List<String> ruleErrors = new ArrayList<>();
            int oversizedHere = 0;
            if (rule == null) {
                ruleErrors.add("Null rule entry");
            } else {
                if (rule.name() == null || rule.name().isBlank()) ruleErrors.add("Missing rule name");
                if (rule.actions().isEmpty() && rule.scores().isEmpty()) ruleErrors.add("Missing action or score");
                for (var c : rule.conditions()) {
                    String vt = c.variable() == null || c.variable().techName() == null ? "" : c.variable().techName().trim().toUpperCase(Locale.ROOT);
                    if (vt.isEmpty()) ruleErrors.add("Condition missing variable");
                    else if (!allowedVars.isEmpty() && !allowedVars.contains(vt)) {
                        unknownVars.add(vt);
                        ruleErrors.add("Unknown or restricted variable '" + vt + "'");
                    }
                    String op = c.operator() == null ? "" : c.operator().trim().toUpperCase(Locale.ROOT);
                    if (!RuleValidation.VALID_OPERATORS.contains(op)) {
                        unsupportedOps.add(op);
                        ruleErrors.add("Unsupported operator '" + c.operator() + "'");
                    }
                    if (c.value() instanceof TextValue tv && tv.values().size() > RuleValidation.MAX_VALUES_PER_CONDITION) {
                        if (autoExtract && isListExtractableOperator(op)) {
                            oversizedHere++;
                            autoExtractableCount++;
                        } else {
                            ruleErrors.add("Condition on " + vt + " exceeds " + RuleValidation.MAX_VALUES_PER_CONDITION
                                    + " inline values (" + tv.values().size() + ")");
                        }
                    }
                }
            }
            if (ruleErrors.isEmpty()) {
                readyCount++;
            } else if (issues.size() < 50) {
                Map<String, Object> issue = new LinkedHashMap<>();
                issue.put("index", i + 1);
                issue.put("name", rule == null ? "(null)" : rule.name());
                issue.put("errors", ruleErrors);
                issues.add(issue);
            }
            if (oversizedHere > 0 && ruleErrors.isEmpty() && issues.size() < 50) {
                Map<String, Object> note = new LinkedHashMap<>();
                note.put("index", i + 1);
                note.put("name", rule.name());
                note.put("autoExtractLists", oversizedHere);
                issues.add(note);
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalRules", incoming.size());
        out.put("bundledLists", req == null || req.lists() == null ? 0 : req.lists().size());
        out.put("readyCount", readyCount);
        out.put("errorCount", incoming.size() - readyCount);
        out.put("autoExtractableConditions", autoExtractableCount);
        out.put("unknownVariables", List.copyOf(unknownVars));
        out.put("unsupportedOperators", List.copyOf(unsupportedOps));
        out.put("issues", issues);
        out.put("canImport", incoming.size() > 0 && readyCount == incoming.size());
        return out;
    }

    /** Applies a validated generic CanonicalRule import into the open draft (optionally extracting >256 value sets into Managed Lists). */
    @Transactional
    @SuppressWarnings("unchecked")
    public Map<String, Object> applyImport(long ruleSetId, ImportRequest req) {
        if (req == null || req.rules() == null || req.rules().isEmpty()) {
            throw new IllegalArgumentException("At least one rule is required to import.");
        }
        Map<String, Object> rs = ruleSets.loadAccessibleRuleSet(ruleSetId);
        String tenantId = (String) rs.get("tenant_id");
        Map<String, Object> draft = ruleSets.openOrGetDraft(ruleSetId);

        if (Boolean.TRUE.equals(req.replaceExisting())) {
            List<Map<String, Object>> existing = (List<Map<String, Object>>) draft.get("rules");
            List<String> existingUuids = existing.stream().map(r -> String.valueOf(r.get("uuid"))).toList();
            if (!existingUuids.isEmpty()) {
                ruleSets.bulkDraftAction(ruleSetId, new RuleSetService.BulkActionRequest(existingUuids, "DELETE", null));
            }
        }

        boolean autoExtract = !Boolean.FALSE.equals(req.autoExtractOversized());
        List<Long> createdListIds = new ArrayList<>();
        Map<Long, ListRefValue> remappedLists = new LinkedHashMap<>();

        // Create portable bundle lists in the target tenant and record oldId -> new ListRefValue mapping
        if (req.lists() != null) {
            for (ImportedList bl : req.lists()) {
                if (bl == null || bl.name() == null || bl.name().isBlank()) continue;
                String mode = ListPatternMatcher.normalizeMode(bl.matchMode());
                Map<String, Object> created = valueLists.create(new CreateListRequest(
                        tenantId, bl.name().trim(),
                        bl.description() != null ? bl.description() : "Imported via promotion bundle",
                        mode, null, null, bl.values() == null ? List.of() : bl.values(), null));
                long newId = ((Number) created.get("id")).longValue();
                createdListIds.add(newId);
                if (bl.id() != null) {
                    remappedLists.put(bl.id(), new ListRefValue(newId, bl.name().trim()));
                }
            }
        }

        int imported = 0;

        for (CanonicalRule raw : req.rules()) {
            List<CanonicalCondition> nextConds = new ArrayList<>(raw.conditions().size());
            for (CanonicalCondition c : raw.conditions()) {
                CanonicalCondition cur = remapListRefs(c, remappedLists);
                if (autoExtract && cur.value() instanceof TextValue tv
                        && tv.values().size() > RuleValidation.MAX_VALUES_PER_CONDITION) {
                    String opUpper = cur.operator() == null ? "EQUALS" : cur.operator().toUpperCase(Locale.ROOT);
                    if (isListExtractableOperator(opUpper)) {
                        List<String> cleaned = deduplicateAndTrim(tv.values());
                        boolean negated = opUpper.startsWith("NOT_");
                        boolean hasWc = cleaned.stream().anyMatch(ListPatternMatcher::hasUnescapedWildcard);
                        String mode = hasWc ? ListPatternMatcher.WILDCARD : ListPatternMatcher.EXACT_IGNORE_CASE;
                        String varTech = cur.variable() != null && cur.variable().techName() != null
                                ? cur.variable().techName() : "VALUES";
                        String listName = truncateName(raw.name() + " · " + varTech, 190);
                        Map<String, Object> created = valueLists.create(new CreateListRequest(
                                tenantId, listName, "Auto-extracted during rule import",
                                mode, null, null, cleaned, null));
                        long lid = ((Number) created.get("id")).longValue();
                        createdListIds.add(lid);
                        cur = new CanonicalCondition(cur.variable(), negated ? "NOT_IN_LIST" : "IN_LIST",
                                cur.matchesWhenAbsent(), new ListRefValue(lid, listName));
                    }
                }
                nextConds.add(cur);
            }
            CanonicalRule normalized = new CanonicalRule(
                    raw.name(), raw.description(), raw.number(), raw.active(),
                    raw.defaultRule(), raw.pinned(), nextConds, raw.actions(),
                    raw.scores(), raw.reviewBy(), raw.group(), raw.shadowOnly(), raw.externalRef());
            ruleSets.addRule(ruleSetId, new SaveRuleRequest(normalized, null, null));
            imported++;
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("importedRules", imported);
        out.put("createdListIds", createdListIds);
        out.put("quality", analyze(ruleSetId));
        return out;
    }

    private static CanonicalCondition remapListRefs(CanonicalCondition cond, Map<Long, ListRefValue> map) {
        if (map.isEmpty() || cond.value() == null) return cond;
        if (cond.value() instanceof ListRefValue lv && map.containsKey(lv.listId())) {
            return new CanonicalCondition(cond.variable(), cond.operator(), cond.matchesWhenAbsent(), map.get(lv.listId()));
        }
        if (cond.value() instanceof CanonicalRule.CompositeValue cv) {
            List<CanonicalRule.CompositeValue.Term> terms = cv.terms().stream().map(t ->
                    t.value() instanceof ListRefValue lv && map.containsKey(lv.listId())
                            ? new CanonicalRule.CompositeValue.Term(t.operator(), map.get(lv.listId()))
                            : t).toList();
            return new CanonicalCondition(cond.variable(), cond.operator(), cond.matchesWhenAbsent(),
                    new CanonicalRule.CompositeValue(cv.all(), terms));
        }
        return cond;
    }

    private static List<String> deduplicateAndTrim(List<String> raw) {
        Set<String> seen = new LinkedHashSet<>();
        List<String> out = new ArrayList<>(raw.size());
        for (String v : raw) {
            if (v == null) continue;
            String t = v.trim();
            if (t.isEmpty()) continue;
            if (seen.add(t.toLowerCase(Locale.ROOT))) {
                out.add(t);
            }
        }
        return out;
    }

    private static boolean isListExtractableOperator(String opUpper) {
        return switch (opUpper) {
            case "EQUALS", "IN", "MATCHES", "NOT_EQUALS", "NOT_IN", "NOT_MATCHES" -> true;
            default -> false;
        };
    }

    private static String truncateName(String s, int max) {
        if (s == null) return "List";
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static java.math.BigDecimal thresholdOf(CanonicalRule rule, String threshVar) {
        for (CanonicalCondition c : rule.conditions()) {
            if (c.variable() != null && threshVar.equalsIgnoreCase(c.variable().techName())) {
                return RuleQualityAnalyzer.thresholdNumber(c);
            }
        }
        return null;
    }

    private static int findVaryingConditionIndex(List<Map<String, Object>> selected) {
        CanonicalRule first = (CanonicalRule) selected.get(0).get("rule");
        for (int idx = 0; idx < first.conditions().size(); idx++) {
            CanonicalCondition c = first.conditions().get(idx);
            if (!RuleQualityAnalyzer.isCombinableCondition(c)) continue;
            String fixedSig = RuleQualityAnalyzer.fixedConditionsSignature(first.conditions(), idx);
            String varTech = c.variable().techName().toUpperCase(Locale.ROOT);
            String op = c.operator().toUpperCase(Locale.ROOT);

            boolean allMatch = true;
            for (int r = 1; r < selected.size(); r++) {
                CanonicalRule other = (CanonicalRule) selected.get(r).get("rule");
                int otherIdx = -1;
                for (int j = 0; j < other.conditions().size(); j++) {
                    CanonicalCondition oc = other.conditions().get(j);
                    if (RuleQualityAnalyzer.isCombinableCondition(oc)
                            && varTech.equalsIgnoreCase(oc.variable().techName())
                            && op.equalsIgnoreCase(oc.operator())
                            && Boolean.TRUE.equals(oc.matchesWhenAbsent()) == Boolean.TRUE.equals(c.matchesWhenAbsent())
                            && oc.value().getClass().equals(c.value().getClass())) {
                        otherIdx = j;
                        break;
                    }
                }
                if (otherIdx < 0
                        || !fixedSig.equals(RuleQualityAnalyzer.fixedConditionsSignature(other.conditions(), otherIdx))) {
                    allMatch = false;
                    break;
                }
            }
            if (allMatch) return idx;
        }
        return -1;
    }

    private static CanonicalCondition findMatchingCondition(CanonicalRule r, String varName, String op) {
        return r.conditions().stream()
                .filter(c -> c.variable() != null && varName.equalsIgnoreCase(c.variable().techName())
                        && op.equalsIgnoreCase(c.operator()))
                .findFirst().orElseThrow();
    }
}
