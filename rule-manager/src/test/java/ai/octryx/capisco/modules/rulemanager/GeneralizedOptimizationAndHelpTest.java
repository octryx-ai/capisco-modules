package ai.octryx.capisco.modules.rulemanager;

import ai.octryx.capisco.moduleapi.ModuleTenantKeyKind;
import ai.octryx.capisco.moduleapi.ModuleTenantScope;
import ai.octryx.capisco.moduleapi.TenantDirectory;
import ai.octryx.capisco.moduleapi.TenantInfo;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.CanonicalAction;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.CanonicalCondition;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.EntryValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.ListRefValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.NumberValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.TextValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.VariableRef;
import ai.octryx.capisco.modules.rulemanager.engine.RuleEvaluator;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService.CleanSweepRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService.ImportRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService.ImportedList;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.CheckRuleRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.CreateRuleSetRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.GatherGroupRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.MoveBlockRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.MoveToGroupRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.PublishRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.ReorderRulesRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.SaveRuleRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.CreateTestCaseRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.ExplainRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.TelemetryRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.CreateTemplateRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.OptionInput;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.VariableInput;
import ai.octryx.capisco.modules.rulemanager.service.ValueListService;
import ai.octryx.capisco.modules.rulemanager.service.ValueListService.CreateListRequest;
import ai.octryx.capisco.modules.rulemanager.store.RuleManagerSchema;
import ai.octryx.capisco.modules.rulemanager.tenant.TenantAccess;
import ai.octryx.capisco.modules.rulemanager.web.RuleSetController;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class GeneralizedOptimizationAndHelpTest {

    private TemplateService templates;
    private ValueListService lists;
    private RuleSetService ruleSets;
    private RuleQualityService quality;
    private SimulationService simulation;
    private RuleSetController controller;
    private long templateId;
    private long ruleSetId;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:rm_gen_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        ModuleTenantScope scope = new ModuleTenantScope() {
            @Override public Optional<Set<String>> visibleTenantKeys(ModuleTenantKeyKind kind) { return Optional.empty(); }
            @Override public boolean unrestricted() { return true; }
        };
        TenantDirectory directory = () -> List.of(new TenantInfo(1L, "Tenant North", null, Map.of(), "tenant-north"));
        TenantAccess tenants = new TenantAccess(scope, directory);
        RuleManagerSchema schema = new RuleManagerSchema(ds);
        lists = new ValueListService(schema, tenants);
        templates = new TemplateService(schema, lists, tenants);
        ruleSets = new RuleSetService(schema, templates, lists, tenants);
        quality = new RuleQualityService(ruleSets, lists);
        simulation = new SimulationService(schema, ruleSets, new RuleEvaluator(), tenants);
        controller = new RuleSetController(ruleSets, quality, tenants);
        controller.setSimulation(simulation);

        // Domain-neutral routing template (proves zero domain hardcoding)
        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "parcel_routing", "Parcel Routing", "Logistics triage", null, null, null, null, null,
                List.of(
                        new VariableInput("REGION", "Region Code", null, "Geo", null, "INPUT", "TEXT", null, false, null, null, null),
                        new VariableInput("WEIGHT", "Weight", null, "Dimensions", "kg", "INPUT", "NUMBER", null, false, null, null, null),
                        new VariableInput("ROUTE", "Route Decision", null, "Decision", null, "OUTPUT", "OPTION", null, true, null, null,
                                List.of(
                                        new OptionInput("EXPRESS", "Express Lane", null, "PASS"),
                                        new OptionInput("HOLD", "Manual Hold", null, "STOP")),
                                "GLOBAL", null, null, null, "DECISION"))));
        templateId = ((Number) tpl.get("id")).longValue();
        ruleSetId = ((Number) ruleSets.create(new CreateRuleSetRequest(
                "tenant-north", templateId, "Warehouse Routing", null, false)).get("id")).longValue();
    }

    @Test
    void telemetryLiveShadowingCleanSweepImportPublishGateAndPerRuleHistoryAllWorkGenerically() {
        CanonicalAction express = new CanonicalAction(new VariableRef("ROUTE", "OPTION", null),
                new EntryValue(true, List.of(new EntryValue.Entry(null, "EXPRESS"))));
        CanonicalAction hold = new CanonicalAction(new VariableRef("ROUTE", "OPTION", null),
                new EntryValue(true, List.of(new EntryValue.Entry(null, "HOLD"))));
        CanonicalCondition euRegion = new CanonicalCondition(new VariableRef("REGION", "TEXT", null),
                "EQUALS", false, new TextValue(List.of("EU-NORTH", "eu-north ")));
        CanonicalCondition heavy = new CanonicalCondition(new VariableRef("WEIGHT", "NUMBER", null),
                "GREATER_OR_EQUAL", false, new NumberValue(List.of(new NumberValue.Range(new BigDecimal("50"), null))));

        // 1. Add rules: #1 broad EU EXPRESS (with hygiene issue), #2 narrower EU+heavy HOLD (shadowed conflict!),
        // #3 unused dead rule, #4 fallback, #5 unreachable after fallback
        ruleSets.addRule(ruleSetId, new SaveRuleRequest(new CanonicalRule(
                "EU Express", null, 1, true, false, false, List.of(euRegion), List.of(express), List.of()), null, null));
        ruleSets.addRule(ruleSetId, new SaveRuleRequest(new CanonicalRule(
                "EU Heavy Hold", null, 2, true, false, false, List.of(euRegion, heavy), List.of(hold), List.of()), null, null));
        ruleSets.addRule(ruleSetId, new SaveRuleRequest(new CanonicalRule(
                "Antarctica Special", null, 3, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("REGION", "TEXT", null), "EQUALS", false, new TextValue(List.of("AQ-*")))),
                List.of(hold), List.of()), null, null));
        ruleSets.addRule(ruleSetId, new SaveRuleRequest(new CanonicalRule(
                "Default Express", null, 4, true, true, false, List.of(), List.of(express), List.of()), null, null));
        ruleSets.addRule(ruleSetId, new SaveRuleRequest(new CanonicalRule(
                "Unreachable Rule", null, 5, true, false, false, List.of(heavy), List.of(hold), List.of()), null, null));

        Map<String, Object> draft = ruleSets.openOrGetDraft(ruleSetId);
        long draftId = ((Number) draft.get("id")).longValue();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> draftRules = (List<Map<String, Object>>) draft.get("rules");
        String euHeavyUuid = String.valueOf(draftRules.get(1).get("uuid"));

        // 2. Live Shadowing Check on #2 catches conflict with broader #1
        Map<String, Object> shadowCheck = ruleSets.checkRuleShadowing(ruleSetId,
                new CheckRuleRequest(euHeavyUuid, 2, (CanonicalRule) draftRules.get(1).get("rule")));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> warnings = (List<Map<String, Object>>) shadowCheck.get("warnings");
        assertThat(warnings).hasSize(1);
        assertThat(warnings.get(0).get("kind")).isEqualTo("SHADOWED_BY_BROADER");
        assertThat(warnings.get(0).get("conflict")).isEqualTo(true);

        // 3. Generic Telemetry over sample events detects dead rule (#3) and always-shadowed rule (#2)
        Map<String, Object> telemetry = simulation.telemetry(new TelemetryRequest(
                ruleSetId, null, draftId, 100,
                List.of(
                        Map.of("REGION", "EU-NORTH", "WEIGHT", "80"),
                        Map.of("REGION", "EU-NORTH", "WEIGHT", "10"),
                        Map.of("REGION", "US-WEST", "WEIGHT", "5"))));
        assertThat(telemetry.get("eventsEvaluated")).isEqualTo(3);
        assertThat(((Number) telemetry.get("deadRulesCount")).intValue()).isGreaterThanOrEqualTo(1);
        assertThat(((Number) telemetry.get("alwaysShadowedCount")).intValue()).isGreaterThanOrEqualTo(1);

        // 4. Safe Clean Sweep trims/deduplicates #1 & #2 (both shared euRegion) and deactivates unreachable #5
        Map<String, Object> sweep = quality.safeCleanSweepInDraft(ruleSetId, new CleanSweepRequest(true, true, true));
        assertThat(sweep.get("hygieneCleanedRules")).isEqualTo(2);
        assertThat(sweep.get("deactivatedShadowedRules")).isEqualTo(1);

        // 5. Generic Import Wizard preview & apply auto-extracts a 300-value inline condition into a Managed List
        List<String> bigCodes = new ArrayList<>();
        for (int i = 0; i < 300; i++) bigCodes.add("HUB-" + i + "-*");
        CanonicalRule oversizedIncoming = new CanonicalRule(
                "Hub Bulk Hold", null, 50, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("REGION", "TEXT", null), "EQUALS", false, new TextValue(bigCodes))),
                List.of(hold), List.of());

        Map<String, Object> preview = quality.previewImport(ruleSetId, new ImportRequest(List.of(oversizedIncoming), true, false));
        assertThat(preview.get("canImport")).isEqualTo(true);
        assertThat(preview.get("autoExtractableConditions")).isEqualTo(1);

        Map<String, Object> imported = quality.applyImport(ruleSetId, new ImportRequest(List.of(oversizedIncoming), true, false));
        assertThat(imported.get("importedRules")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        List<Long> createdLists = (List<Long>) imported.get("createdListIds");
        assertThat(createdLists).hasSize(1);

        // 6. Pre-Publish Safety Gate checks regression tests & blockers, then Publish stores changeNote
        simulation.createTestCase(ruleSetId, new CreateTestCaseRequest(
                "EU express passes", null, Map.of("REGION", "EU-NORTH", "WEIGHT", "5"), "ROUTE", "EXPRESS"));
        Map<String, Object> gate = controller.publishCheck(ruleSetId);
        assertThat(gate.get("ready")).isEqualTo(true);

        Map<String, Object> pub1 = ruleSets.publish(ruleSetId, new PublishRequest("Initial clean routing release"));
        assertThat(pub1.get("changeNote")).isEqualTo("Initial clean routing release");

        // 7. Modify rule #1 in v2 and verify Per-Rule History tracks both versions + change notes
        Map<String, Object> draft2 = ruleSets.openOrGetDraft(ruleSetId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> d2Rules = (List<Map<String, Object>>) draft2.get("rules");
        String firstUuid = String.valueOf(d2Rules.get(0).get("uuid"));
        CanonicalRule firstRule = (CanonicalRule) d2Rules.get(0).get("rule");
        ruleSets.updateRule(ruleSetId, firstUuid, new SaveRuleRequest(
                new CanonicalRule("EU Express v2", "Updated desc", firstRule.number(), true, false, false,
                        firstRule.conditions(), firstRule.actions(), firstRule.scores(), null, "Core"),
                ((Number) d2Rules.get(0).get("version")).intValue(), null));
        ruleSets.publish(ruleSetId, new PublishRequest("Renamed EU Express rule"));

        List<Map<String, Object>> history = ruleSets.ruleHistory(ruleSetId, firstUuid, firstRule.number());
        assertThat(history).hasSize(2);
        assertThat(history.get(0).get("changeKind")).isEqualTo("MODIFIED");
        assertThat(history.get(0).get("changeNote")).isEqualTo("Renamed EU Express rule");
        assertThat(history.get(1).get("changeKind")).isEqualTo("CREATED");
        assertThat(history.get(1).get("changeNote")).isEqualTo("Initial clean routing release");
    }

    @Test
    void shadowModePromotionBundleRemappingExternalRefAndHealthSummary() {
        long srcListId = ((Number) lists.create(new CreateListRequest(
                "tenant-north", "Priority Hubs", "Hubs routed express", "WILDCARD", null, null,
                List.of("HUB-FAST-*"), null)).get("id")).longValue();

        CanonicalAction express = new CanonicalAction(new VariableRef("ROUTE", "OPTION", null),
                new EntryValue(true, List.of(new EntryValue.Entry(null, "EXPRESS"))));
        CanonicalAction hold = new CanonicalAction(new VariableRef("ROUTE", "OPTION", null),
                new EntryValue(true, List.of(new EntryValue.Entry(null, "HOLD"))));

        // #1 Shadow-only rule (observe only) with externalRef and expired reviewBy
        ruleSets.addRule(ruleSetId, new SaveRuleRequest(new CanonicalRule(
                "Observe High-Risk Hub", null, 1, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("REGION", "TEXT", null),
                        "STARTS_WITH", false, new TextValue(List.of("HUB-")))),
                List.of(hold), List.of(), "2020-01-01", "Experiments", true, "POL-42"), null, null));

        // #2 Enforced rule using the managed list
        ruleSets.addRule(ruleSetId, new SaveRuleRequest(new CanonicalRule(
                "Express Priority Hubs", null, 2, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("REGION", "TEXT", null),
                        "IN_LIST", false, new ListRefValue(srcListId, "Priority Hubs"))),
                List.of(express), List.of(), null, "Core", false, "POL-99"), null, null));

        // Explain: #1 fires in shadow mode WITHOUT applying HOLD; #2 decides EXPRESS!
        Map<String, Object> trace = simulation.explain(new ExplainRequest(
                ruleSetId, null, null, null, Map.of("REGION", "HUB-FAST-01")));
        assertThat(trace.get("outputs")).isEqualTo(Map.of("ROUTE", "EXPRESS"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> traceRules = (List<Map<String, Object>>) trace.get("rules");
        assertThat(traceRules.get(0).get("shadowOnly")).isEqualTo(true);
        assertThat(traceRules.get(0).get("fired")).isEqualTo(true);
        assertThat(traceRules.get(0).get("actionsApplied")).isEqualTo(false);
        assertThat(traceRules.get(1).get("actionsApplied")).isEqualTo(true);

        // Fuzzy search finds rule by externalRef "POL-42"
        List<Map<String, Object>> refHits = ruleSets.searchRules(ruleSetId, "POL-42");
        assertThat(refHits).hasSize(1);
        assertThat(refHits.get(0).get("name")).isEqualTo("Observe High-Risk Hub");

        // Governance health summary aggregates open drafts, expired rules, and shadow rules
        Map<String, Object> health = ruleSets.healthSummary();
        assertThat(health.get("openDraftsCount")).isEqualTo(1);
        assertThat(health.get("expiredRulesCount")).isEqualTo(1);
        assertThat(health.get("shadowRulesCount")).isEqualTo(1);
        assertThat(health.get("totalActiveRules")).isEqualTo(2);

        // Export portable promotion bundle & import into a fresh target rule set -> listId auto-remaps!
        Map<String, Object> bundle = ruleSets.exportBundle(ruleSetId, true);
        assertThat(bundle.get("ruleCount")).isEqualTo(2);
        assertThat(bundle.get("listCount")).isEqualTo(1);

        long targetRsId = ((Number) ruleSets.create(new CreateRuleSetRequest(
                "tenant-north", templateId, "Prod Routing Target", null, false)).get("id")).longValue();

        @SuppressWarnings("unchecked")
        List<CanonicalRule> bundleRules = (List<CanonicalRule>) bundle.get("rules");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rawLists = (List<Map<String, Object>>) bundle.get("lists");
        List<ImportedList> importedLists = rawLists.stream().map(m -> new ImportedList(
                ((Number) m.get("id")).longValue(),
                (String) m.get("name"),
                null,
                (String) m.get("matchMode"),
                (List<String>) m.get("values"))).toList();

        Map<String, Object> applied = quality.applyImport(targetRsId,
                new ImportRequest(bundleRules, true, true, importedLists));
        assertThat(applied.get("importedRules")).isEqualTo(2);
        @SuppressWarnings("unchecked")
        List<Long> newListIds = (List<Long>) applied.get("createdListIds");
        assertThat(newListIds).hasSize(1);
        assertThat(newListIds.get(0)).isNotEqualTo(srcListId);

        // Verify target rule set evaluates identically using its remapped list!
        Map<String, Object> targetExplain = simulation.explain(new ExplainRequest(
                targetRsId, null, null, null, Map.of("REGION", "HUB-FAST-99")));
        assertThat(targetExplain.get("outputs")).isEqualTo(Map.of("ROUTE", "EXPRESS"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void moveRuleToGroupAndGatherGroupKeepExecutionOrderConsistent() {
        long rsId = ((Number) ruleSets.create(new CreateRuleSetRequest(
                "tenant-north", templateId, "Group Folder Test", null, false)).get("id")).longValue();
        CanonicalAction express = new CanonicalAction(
                new VariableRef("ROUTE", "OPTION", null),
                new EntryValue(true, List.of(new EntryValue.Entry(null, "EXPRESS"))));

        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Rule A1", null, 1, true, false, false, List.of(), List.of(express), List.of(),
                null, "Alpha", false, null), null, null));
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Rule B1", null, 2, true, false, false, List.of(), List.of(express), List.of(),
                null, "Beta", false, null), null, null));
        Map<String, Object> after3 = ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Rule C1", null, 3, true, false, false, List.of(), List.of(express), List.of(),
                null, null, false, null), null, null));
        List<Map<String, Object>> rules = (List<Map<String, Object>>) after3.get("rules");
        String uuidC1 = (String) rules.get(2).get("uuid");

        // Move C1 into Alpha WITHOUT moving position -> creates a split Alpha (pos 1 and pos 3)
        Map<String, Object> splitDraft = ruleSets.moveRuleToGroup(rsId,
                new MoveToGroupRequest(uuidC1, "Alpha", false));
        List<Map<String, Object>> splitRules = (List<Map<String, Object>>) splitDraft.get("rules");
        assertThat(splitRules.stream().map(r -> r.get("name")).toList())
                .containsExactly("Rule A1", "Rule B1", "Rule C1");
        assertThat(((CanonicalRule) splitRules.get(2).get("rule")).group()).isEqualTo("Alpha");

        // Gather Alpha -> pulls Rule C1 right after Rule A1 (pos 1, 2) before Rule B1 (pos 3)
        Map<String, Object> gatheredDraft = ruleSets.gatherGroup(rsId, new GatherGroupRequest("Alpha"));
        List<Map<String, Object>> gatheredRules = (List<Map<String, Object>>) gatheredDraft.get("rules");
        assertThat(gatheredRules.stream().map(r -> r.get("name")).toList())
                .containsExactly("Rule A1", "Rule C1", "Rule B1");

        // Move Rule B1 into Alpha WITH placeInGroupBlock = true -> placed right at end of Alpha block
        String uuidB1 = (String) gatheredRules.get(2).get("uuid");
        Map<String, Object> movedDraft = ruleSets.moveRuleToGroup(rsId,
                new MoveToGroupRequest(uuidB1, "Alpha", true));
        List<Map<String, Object>> movedRules = (List<Map<String, Object>>) movedDraft.get("rules");
        assertThat(((CanonicalRule) movedRules.get(2).get("rule")).group()).isEqualTo("Alpha");

        // Block move: move [Rule C1, Rule B1] as a contiguous block to position 1 -> [C1, B1, A1]
        List<String> beforeBlock = movedRules.stream().map(r -> (String) r.get("uuid")).toList();
        String uuidC1After = (String) movedRules.get(1).get("uuid");
        Map<String, Object> blockDraft = ruleSets.moveBlock(rsId,
                new MoveBlockRequest(List.of(uuidC1After, uuidB1), 1));
        List<Map<String, Object>> blockRules = (List<Map<String, Object>>) blockDraft.get("rules");
        assertThat(blockRules.stream().map(r -> r.get("name")).toList())
                .containsExactly("Rule C1", "Rule B1", "Rule A1");

        // Lossless Undo via reorderRules restores exact previous order [A1, C1, B1]
        Map<String, Object> undone = ruleSets.reorderRules(rsId, new ReorderRulesRequest(beforeBlock));
        List<Map<String, Object>> undoneRules = (List<Map<String, Object>>) undone.get("rules");
        assertThat(undoneRules.stream().map(r -> r.get("name")).toList())
                .containsExactly("Rule A1", "Rule C1", "Rule B1");
    }
}
