package ai.octryx.capisco.modules.rulemanager;

import ai.octryx.capisco.moduleapi.ModuleTenantKeyKind;
import ai.octryx.capisco.moduleapi.ModuleTenantScope;
import ai.octryx.capisco.moduleapi.TenantDirectory;
import ai.octryx.capisco.moduleapi.TenantInfo;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.CanonicalAction;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.CanonicalCondition;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.EntryValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.NumberValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.TextValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.VariableRef;
import ai.octryx.capisco.modules.rulemanager.engine.RuleEvaluator;
import ai.octryx.capisco.modules.rulemanager.engine.RuleQualityAnalyzer.Finding;
import ai.octryx.capisco.modules.rulemanager.engine.RuleQualityAnalyzer.QualityReport;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService.CleanFamilyRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService.MergeRulesRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.CreateRuleSetRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.SaveRuleRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.ExplainRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.CreateTemplateRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.OptionInput;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.VariableInput;
import ai.octryx.capisco.modules.rulemanager.service.ValueListService;
import ai.octryx.capisco.modules.rulemanager.store.RuleManagerSchema;
import ai.octryx.capisco.modules.rulemanager.tenant.TenantAccess;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RuleQualityTest {

    private TemplateService templates;
    private RuleSetService ruleSets;
    private RuleQualityService quality;
    private SimulationService simulation;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:rm_qual_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        ModuleTenantScope scope = new ModuleTenantScope() {
            @Override public Optional<Set<String>> visibleTenantKeys(ModuleTenantKeyKind kind) { return Optional.empty(); }
            @Override public boolean unrestricted() { return true; }
        };
        TenantDirectory directory = () -> List.of(new TenantInfo(1L, "Tenant North", null, Map.of(), "tenant-north"));
        TenantAccess tenants = new TenantAccess(scope, directory);
        RuleManagerSchema schema = new RuleManagerSchema(ds);
        ValueListService lists = new ValueListService(schema, tenants);
        templates = new TemplateService(schema, lists, tenants);
        ruleSets = new RuleSetService(schema, templates, lists, tenants);
        quality = new RuleQualityService(ruleSets, lists);
        simulation = new SimulationService(schema, ruleSets, new RuleEvaluator(), tenants);
    }

    @Test
    void detectsOrderSafeMergeShadowingHygieneAndExecutesOneClickMergeWithWildcardList() {
        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "qual_tpl", "Quality Template", null, null, null, null, null, null,
                List.of(
                        new VariableInput("MERCHANT", "Merchant", null, "Merchant", null,
                                "INPUT", "TEXT", null, false, null, null, null),
                        new VariableInput("AMOUNT", "Amount", null, "Payment", null,
                                "INPUT", "NUMBER", null, false, null, null, null),
                        new VariableInput("ACTION", "Action", null, "Decision", null,
                                "OUTPUT", "OPTION", null, true, null, null,
                                List.of(
                                        new OptionInput("ALLOW", "Allow", null, "PASS"),
                                        new OptionInput("BLOCK", "Block", null, "STOP")),
                                "GLOBAL", null, null, null, "DECISION"))));
        long templateId = ((Number) tpl.get("id")).longValue();
        long rsId = ((Number) ruleSets.create(new CreateRuleSetRequest(
                "tenant-north", templateId, "Consolidation Demo", null, false)).get("id")).longValue();

        CanonicalAction block = new CanonicalAction(new VariableRef("ACTION", "OPTION", null),
                new EntryValue(true, List.of(new EntryValue.Entry(null, "BLOCK"))));
        CanonicalAction allow = new CanonicalAction(new VariableRef("ACTION", "OPTION", null),
                new EntryValue(true, List.of(new EntryValue.Entry(null, "ALLOW"))));
        CanonicalCondition amt100 = new CanonicalCondition(new VariableRef("AMOUNT", "NUMBER", null),
                "GREATER_OR_EQUAL", false, new NumberValue(List.of(new NumberValue.Range(new BigDecimal("100"), null))));

        // 3 mergeable rules differing only on MERCHANT (with a duplicate & trailing space for hygiene test!)
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Block Shop A", null, 1, true, false, false,
                List.of(amt100, new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                        "EQUALS", false, new TextValue(List.of("SHOP-A*", "shop-a* ")))),
                List.of(block), List.of()), null, null));
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Block Shop B", null, 2, true, false, false,
                List.of(amt100, new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                        "EQUALS", false, new TextValue(List.of("SHOP-B*")))),
                List.of(block), List.of()), null, null));
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Block Shop C", null, 3, true, false, false,
                List.of(amt100, new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                        "EQUALS", false, new TextValue(List.of("SHOP-C-###")))),
                List.of(block), List.of()), null, null));

        // Shadowed rule: sits after an unconditional fallback rule!
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Default Allow", null, 4, true, true, false,
                List.of(), List.of(allow), List.of()), null, null));
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Unreachable after default", null, 5, true, false, false,
                List.of(amt100), List.of(block), List.of()), null, null));

        QualityReport before = quality.analyze(rsId);
        assertThat(before.activeRules()).isEqualTo(5);
        assertThat(before.potentialRuleReduction()).isEqualTo(3); // 2 from 3->1 merge + 1 shadowed
        assertThat(before.orderSafeMergeGroups()).isEqualTo(1);
        assertThat(before.findings()).extracting(Finding::kind)
                .contains("MERGE_CANDIDATE", "SHADOWED_RULE", "VALUE_HYGIENE");

        Finding mergeFinding = before.findings().stream()
                .filter(f -> "MERGE_CANDIDATE".equals(f.kind()))
                .findFirst().orElseThrow();
        assertThat(mergeFinding.orderSafe()).isTrue();
        assertThat(mergeFinding.rules()).hasSize(3);

        // Execute 1-click merge into a Managed WILDCARD List in draft
        Map<String, Object> merged = quality.mergeInDraft(rsId, new MergeRulesRequest(
                mergeFinding.rules().stream().map(r -> r.uuid()).toList(),
                "Blocked Shops Consolidated", true, "Blocked Shop Patterns"));

        assertThat(merged.get("rulesRemoved")).isEqualTo(2);
        assertThat(merged.get("createdListId")).isNotNull();

        QualityReport after = (QualityReport) merged.get("quality");
        assertThat(after.activeRules()).isEqualTo(3); // 5 -> 3 rules!
        assertThat(after.orderSafeMergeGroups()).isEqualTo(0);

        // Verify exact semantic equivalence via SimulationService.explain!
        Map<String, Object> hitC = simulation.explain(new ExplainRequest(
                rsId, null, null, null, Map.of("AMOUNT", "250", "MERCHANT", "shop-c-042")));
        assertThat(hitC.get("outputs")).isEqualTo(Map.of("ACTION", "BLOCK"));

        Map<String, Object> miss = simulation.explain(new ExplainRequest(
                rsId, null, null, null, Map.of("AMOUNT", "250", "MERCHANT", "trusted-store")));
        assertThat(miss.get("outputs")).isEqualTo(Map.of("ACTION", "ALLOW"));
    }

    @Test
    void flagsInterveningDifferentActionRuleAsNotOrderSafe() {
        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "order_tpl", "Order Template", null, null, null, null, null, null,
                List.of(
                        new VariableInput("MERCHANT", "Merchant", null, null, null, "INPUT", "TEXT", null, false, null, null, null),
                        new VariableInput("ACTION", "Action", null, null, null, "OUTPUT", "OPTION", null, true, null, null,
                                List.of(new OptionInput("ALLOW", "Allow", null, "PASS"), new OptionInput("BLOCK", "Block", null, "STOP")),
                                "GLOBAL", null, null, null, "DECISION"))));
        long templateId = ((Number) tpl.get("id")).longValue();
        long rsId = ((Number) ruleSets.create(new CreateRuleSetRequest(
                "tenant-north", templateId, "Order Safety", null, false)).get("id")).longValue();

        CanonicalAction block = new CanonicalAction(new VariableRef("ACTION", "OPTION", null),
                new EntryValue(true, List.of(new EntryValue.Entry(null, "BLOCK"))));
        CanonicalAction allow = new CanonicalAction(new VariableRef("ACTION", "OPTION", null),
                new EntryValue(true, List.of(new EntryValue.Entry(null, "ALLOW"))));

        // Rule 1: BLOCK Shop A, Rule 2: ALLOW VIP (different action in between!), Rule 3: BLOCK Shop B
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule("Block A", null, 1, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null), "EQUALS", false, new TextValue(List.of("A")))),
                List.of(block), List.of()), null, null));
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule("Allow VIP", null, 2, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null), "EQUALS", false, new TextValue(List.of("VIP*")))),
                List.of(allow), List.of()), null, null));
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule("Block B", null, 3, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null), "EQUALS", false, new TextValue(List.of("B")))),
                List.of(block), List.of()), null, null));

        QualityReport report = quality.analyze(rsId);
        Finding f = report.findings().stream().filter(x -> "MERGE_CANDIDATE".equals(x.kind())).findFirst().orElseThrow();
        assertThat(f.orderSafe()).isFalse();
        assertThat(f.summary()).contains("Allow VIP");
    }

    @Test
    void detectsThresholdFamilyCrossTierOverlapsAndExtractsTiersToManagedLists() {
        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "tier_tpl", "Tiered Template", null, null, null, null, null, null,
                List.of(
                        new VariableInput("MERCHANT", "Merchant", null, "Merchant", null, "INPUT", "TEXT", null, false, null, null, null),
                        new VariableInput("AMOUNT", "Amount", null, "Payment", null, "INPUT", "NUMBER", null, false, null, null, null),
                        new VariableInput("SCORE", "Score", null, "Risk", null, "INPUT", "NUMBER", null, false, null, null, null),
                        new VariableInput("ACTION", "Action", null, "Decision", null, "OUTPUT", "OPTION", null, true, null, null,
                                List.of(new OptionInput("ALLOW", "Allow", null, "PASS"), new OptionInput("BLOCK", "Block", null, "STOP")),
                                "GLOBAL", null, null, null, "DECISION"))));
        long templateId = ((Number) tpl.get("id")).longValue();
        long rsId = ((Number) ruleSets.create(new CreateRuleSetRequest(
                "tenant-north", templateId, "Tiered Screening", null, false)).get("id")).longValue();

        CanonicalAction block = new CanonicalAction(new VariableRef("ACTION", "OPTION", null),
                new EntryValue(true, List.of(new EntryValue.Entry(null, "BLOCK"))));
        CanonicalCondition scoreGt30 = new CanonicalCondition(new VariableRef("SCORE", "NUMBER", null),
                "GREATER_THAN", false, new NumberValue(List.of(new NumberValue.Range(new BigDecimal("30"), null))));

        // Tier 1: any amount (no AMOUNT condition)
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule("Merchant any amount", null, 10, true, false, false,
                List.of(scoreGt30, new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                        "EQUALS", false, new TextValue(List.of("BAD-ANY*", "OVERLAP-SHOP")))),
                List.of(block), List.of()), null, null));
        // Tier 2: > 50 (contains unique value)
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule("Merchant > 50", null, 20, true, false, false,
                List.of(scoreGt30,
                        new CanonicalCondition(new VariableRef("AMOUNT", "NUMBER", null), "GREATER_THAN", false,
                                new NumberValue(List.of(new NumberValue.Range(new BigDecimal("50"), null)))),
                        new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                                "EQUALS", false, new TextValue(List.of("BAD-50*")))),
                List.of(block), List.of()), null, null));
        // Tier 3: > 100 (duplicates OVERLAP-SHOP from "any" AND BAD-50* from "> 50"!)
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule("Merchant > 100", null, 30, true, false, false,
                List.of(scoreGt30,
                        new CanonicalCondition(new VariableRef("AMOUNT", "NUMBER", null), "GREATER_THAN", false,
                                new NumberValue(List.of(new NumberValue.Range(new BigDecimal("100"), null)))),
                        new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                                "EQUALS", false, new TextValue(List.of("OVERLAP-SHOP", "BAD-50*", "BAD-100-###")))),
                List.of(block), List.of()), null, null));

        QualityReport before = quality.analyze(rsId);
        Finding family = before.findings().stream()
                .filter(f -> "THRESHOLD_FAMILY".equals(f.kind()))
                .findFirst().orElseThrow();

        assertThat(family.thresholdVariable()).isEqualTo("AMOUNT");
        assertThat(family.varyingVariable()).isEqualTo("MERCHANT");
        assertThat(family.tiers()).hasSize(3);
        assertThat(family.tiers()).extracting(t -> t.thresholdLabel()).containsExactly("any", "> 50", "> 100");
        assertThat(family.overlapCount()).isEqualTo(2);

        // Clean cross-tier overlaps & extract all 3 tiers to named Managed Lists
        Map<String, Object> cleaned = quality.cleanFamilyInDraft(rsId, new CleanFamilyRequest(
                family.rules().stream().map(r -> r.uuid()).toList(),
                "MERCHANT", "AMOUNT", true, true));

        assertThat(cleaned.get("rulesUpdated")).isEqualTo(3);
        assertThat(cleaned.get("overlapsRemoved")).isEqualTo(2);
        @SuppressWarnings("unchecked")
        List<Long> listIds = (List<Long>) cleaned.get("createdListIds");
        assertThat(listIds).hasSize(3);

        // Semantic parity: BAD-100-042 at amount 150 still blocks, at amount 75 does not block
        Map<String, Object> hit150 = simulation.explain(new ExplainRequest(
                rsId, null, null, null, Map.of("SCORE", "50", "AMOUNT", "150", "MERCHANT", "bad-100-042")));
        assertThat(hit150.get("outputs")).isEqualTo(Map.of("ACTION", "BLOCK"));

        Map<String, Object> miss75 = simulation.explain(new ExplainRequest(
                rsId, null, null, null, Map.of("SCORE", "50", "AMOUNT", "75", "MERCHANT", "bad-100-042")));
        assertThat(miss75.get("outputs")).isEqualTo(Map.of());
    }

    @Test
    void detectsExpiredAndExpiringTemporaryRules() {
        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "exp_tpl", "Expiry Template", null, null, null, null, null, null,
                List.of(
                        new VariableInput("MERCHANT", "Merchant", null, null, null, "INPUT", "TEXT", null, false, null, null, null),
                        new VariableInput("ACTION", "Action", null, null, null, "OUTPUT", "OPTION", null, true, null, null,
                                List.of(new OptionInput("ALLOW", "Allow", null, "PASS")),
                                "GLOBAL", null, null, null, "DECISION"))));
        long templateId = ((Number) tpl.get("id")).longValue();
        long rsId = ((Number) ruleSets.create(new CreateRuleSetRequest(
                "tenant-north", templateId, "Temp Exceptions", null, false)).get("id")).longValue();

        CanonicalAction allow = new CanonicalAction(new VariableRef("ACTION", "OPTION", null),
                new EntryValue(true, List.of(new EntryValue.Entry(null, "ALLOW"))));
        String soon = java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(3).toString();
        String farFuture = java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(90).toString();

        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Past promo exception", null, 1, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null), "EQUALS", false, new TextValue(List.of("OLD")))),
                List.of(allow), List.of(), "2020-01-01"), null, null));
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Soon promo exception", null, 2, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null), "EQUALS", false, new TextValue(List.of("SOON")))),
                List.of(allow), List.of(), soon), null, null));
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Long term rule", null, 3, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null), "EQUALS", false, new TextValue(List.of("LONG")))),
                List.of(allow), List.of(), farFuture), null, null));

        QualityReport report = quality.analyze(rsId);
        List<Finding> expiring = report.findings().stream()
                .filter(f -> "EXPIRED_RULE".equals(f.kind()))
                .toList();
        assertThat(expiring).hasSize(2);
        assertThat(expiring).anySatisfy(f -> {
            assertThat(f.severity()).isEqualTo("HIGH");
            assertThat(f.title()).contains("Past promo exception");
        });
        assertThat(expiring).anySatisfy(f -> {
            assertThat(f.severity()).isEqualTo("MEDIUM");
            assertThat(f.title()).contains("Soon promo exception");
        });
    }
}
