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
import ai.octryx.capisco.modules.rulemanager.engine.RuleQualityAnalyzer.QualityReport;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.BulkActionRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.CreateRuleSetRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.MoveRuleRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.SaveRuleRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.ExplainRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.CreateTemplateRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.OptionInput;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.VariableInput;
import ai.octryx.capisco.modules.rulemanager.service.ValueListService;
import ai.octryx.capisco.modules.rulemanager.service.ValueListService.CreateListRequest;
import ai.octryx.capisco.modules.rulemanager.store.RuleManagerSchema;
import ai.octryx.capisco.modules.rulemanager.tenant.TenantAccess;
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

class Scale500RulesTest {

    private TemplateService templates;
    private ValueListService valueLists;
    private RuleSetService ruleSets;
    private RuleQualityService quality;
    private SimulationService simulation;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:rm_scale_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        ModuleTenantScope scope = new ModuleTenantScope() {
            @Override public Optional<Set<String>> visibleTenantKeys(ModuleTenantKeyKind kind) { return Optional.empty(); }
            @Override public boolean unrestricted() { return true; }
        };
        TenantDirectory directory = () -> List.of(new TenantInfo(1L, "Tenant North", null, Map.of(), "tenant-north"));
        TenantAccess tenants = new TenantAccess(scope, directory);
        RuleManagerSchema schema = new RuleManagerSchema(ds);
        valueLists = new ValueListService(schema, tenants);
        templates = new TemplateService(schema, valueLists, tenants);
        ruleSets = new RuleSetService(schema, templates, valueLists, tenants);
        quality = new RuleQualityService(ruleSets, valueLists);
        simulation = new SimulationService(schema, ruleSets, new RuleEvaluator(), tenants);
    }

    @Test
    void supportsNotStartsWithNotEndsWithAndPreservesCjkUnicodeWithoutCorruption() {
        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "op_cjk_tpl", "Operators & CJK Template", null, null, null, null, null, null,
                List.of(
                        new VariableInput("MERCHANT", "Merchant", null, null, null, "INPUT", "TEXT", null, false, null, null, null),
                        new VariableInput("ACTION", "Action", null, null, null, "OUTPUT", "OPTION", null, true, null, null,
                                List.of(new OptionInput("ALLOW", "Allow", null, "PASS"), new OptionInput("BLOCK", "Block", null, "STOP")),
                                "GLOBAL", null, null, null, "DECISION"))));
        long templateId = ((Number) tpl.get("id")).longValue();

        String longCjkJp = "東京オンラインマーケット株式会社・新宿本店テスト店舗" + "あいうえお".repeat(15);
        String longCjkZh = "上海国际电子商务有限公司测试商户名称" + "商品测试".repeat(15);
        Map<String, Object> list = valueLists.create(new CreateListRequest(
                "tenant-north", "CJK Merchants", "UTF-8 roundtrip check", "WILDCARD", null, null,
                List.of(longCjkJp, longCjkZh, "東京*店舗"), null));
        long listId = ((Number) list.get("id")).longValue();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> savedEntries = (List<Map<String, Object>>) list.get("entries");
        assertThat(savedEntries).hasSize(3);
        assertThat(savedEntries).allSatisfy(e -> {
            assertThat(String.valueOf(e.get("techValue"))).doesNotContain("\uFFFD");
            assertThat(String.valueOf(e.get("label"))).doesNotContain("\uFFFD");
        });
        assertThat(savedEntries.get(0).get("label")).isEqualTo(longCjkJp);
        assertThat(savedEntries.get(1).get("label")).isEqualTo(longCjkZh);

        long rsId = ((Number) ruleSets.create(new CreateRuleSetRequest(
                "tenant-north", templateId, "Operators Check", null, false)).get("id")).longValue();

        CanonicalAction block = new CanonicalAction(new VariableRef("ACTION", "OPTION", null),
                new EntryValue(true, List.of(new EntryValue.Entry(null, "BLOCK"))));

        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Non-trusted prefix and suffix", null, 1, true, false, false,
                List.of(
                        new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                                "NOT_STARTS_WITH", false, new TextValue(List.of("TRUSTED-", "VIP-"))),
                        new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                                "NOT_ENDS_WITH", false, new TextValue(List.of("-SAFE", ".CH")))),
                List.of(block), List.of(), null, "Prefix Filters"), null, null));

        // Matches: neither starts with TRUSTED-/VIP- nor ends with -SAFE/.CH
        assertThat(simulation.explain(new ExplainRequest(rsId, null, null, null,
                Map.of("MERCHANT", "UNKNOWN-SHOP"))).get("outputs")).isEqualTo(Map.of("ACTION", "BLOCK"));
        // Does not match: starts with TRUSTED-
        assertThat(simulation.explain(new ExplainRequest(rsId, null, null, null,
                Map.of("MERCHANT", "trusted-partner"))).get("outputs")).isEqualTo(Map.of());
        // Does not match: ends with .CH
        assertThat(simulation.explain(new ExplainRequest(rsId, null, null, null,
                Map.of("MERCHANT", "shop.ch"))).get("outputs")).isEqualTo(Map.of());

        // CJK wildcard list lookup via rule
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "CJK list rule", null, 2, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                        "IN_LIST", false, new ListRefValue(listId, "CJK Merchants"))),
                List.of(block), List.of(), null, "CJK"), null, null));

        assertThat(simulation.explain(new ExplainRequest(rsId, null, null, null,
                Map.of("MERCHANT", "trusted-東京テスト店舗"))).get("outputs")).isEqualTo(Map.of());
        assertThat(simulation.explain(new ExplainRequest(rsId, null, null, null,
                Map.of("MERCHANT", "東京ABC店舗.CH"))).get("outputs")).isEqualTo(Map.of());
        assertThat(simulation.explain(new ExplainRequest(rsId, null, null, null,
                Map.of("MERCHANT", "東京ABC店舗"))).get("outputs")).isEqualTo(Map.of("ACTION", "BLOCK"));
    }

    @Test
    void handles500RulesFastAcrossQualitySearchExplainMoveAndBulkActions() {
        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "scale_tpl", "Scale 500 Template", null, null, null, null, null, null,
                List.of(
                        new VariableInput("MERCHANT", "Merchant", null, "Merchant", null, "INPUT", "TEXT", null, false, null, null, null),
                        new VariableInput("COUNTRY", "Country", null, "Geo", null, "INPUT", "TEXT", null, false, null, null, null),
                        new VariableInput("AMOUNT", "Amount", null, "Payment", null, "INPUT", "NUMBER", null, false, null, null, null),
                        new VariableInput("ACTION", "Action", null, "Decision", null, "OUTPUT", "OPTION", null, true, null, null,
                                List.of(new OptionInput("ALLOW", "Allow", null, "PASS"), new OptionInput("BLOCK", "Block", null, "STOP")),
                                "GLOBAL", null, null, null, "DECISION"))));
        long templateId = ((Number) tpl.get("id")).longValue();

        List<String> bigListVals = new ArrayList<>(1000);
        for (int i = 0; i < 1000; i++) bigListVals.add("MERCHANT-PATTERN-" + i + "-*");
        long listId = ((Number) valueLists.create(new CreateListRequest(
                "tenant-north", "Large Merchant List", null, "WILDCARD", null, null, bigListVals, null)).get("id")).longValue();

        long rsId = ((Number) ruleSets.create(new CreateRuleSetRequest(
                "tenant-north", templateId, "500-Rule Tenant", null, false)).get("id")).longValue();

        CanonicalAction block = new CanonicalAction(new VariableRef("ACTION", "OPTION", null),
                new EntryValue(true, List.of(new EntryValue.Entry(null, "BLOCK"))));
        String[] groups = {"Whitelists", "Onboarding", "Scam", "Threshold Tiers", "Temp Exceptions"};

        List<String> createdUuids = new ArrayList<>(500);
        for (int i = 1; i <= 500; i++) {
            CanonicalCondition c1 = i % 10 == 0
                    ? new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                            "IN_LIST", false, new ListRefValue(listId, "Large Merchant List"))
                    : new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                            "EQUALS", false, new TextValue(List.of("SHOP-" + i, "ALIAS-" + i)));
            CanonicalCondition c2 = new CanonicalCondition(new VariableRef("AMOUNT", "NUMBER", null),
                    "GREATER_OR_EQUAL", false, new NumberValue(List.of(new NumberValue.Range(BigDecimal.valueOf(i * 10L), null))));
            CanonicalRule rule = new CanonicalRule(
                    "Rule #" + i + " screening", null, i, true, false, false,
                    List.of(c1, c2), List.of(block), List.of(), null, groups[i % groups.length]);
            ruleSets.addRule(rsId, new SaveRuleRequest(rule, null, null));
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> draftRules = (List<Map<String, Object>>) ruleSets.openOrGetDraft(rsId).get("rules");
        assertThat(draftRules).hasSize(500);
        for (Map<String, Object> r : draftRules) createdUuids.add(String.valueOf(r.get("uuid")));

        // Benchmark Quality, Fuzzy Search, Explain, and Move on 500 rules
        long t0 = System.nanoTime();
        QualityReport report = quality.analyze(rsId);
        long qualityMs = (System.nanoTime() - t0) / 1_000_000L;
        assertThat(report.totalRules()).isEqualTo(500);
        assertThat(qualityMs).isLessThan(3000L);

        long t1 = System.nanoTime();
        List<Map<String, Object>> searchHits = ruleSets.searchRules(rsId, "SHOP-487");
        long searchMs = (System.nanoTime() - t1) / 1_000_000L;
        assertThat(searchHits).isNotEmpty();
        assertThat(searchHits.get(0).get("ruleNumber")).isEqualTo(487);
        assertThat(searchMs).isLessThan(3000L);

        long t2 = System.nanoTime();
        Map<String, Object> explained = simulation.explain(new ExplainRequest(
                rsId, null, null, null, Map.of("MERCHANT", "SHOP-487", "AMOUNT", "9999")));
        long explainMs = (System.nanoTime() - t2) / 1_000_000L;
        assertThat(explained.get("outputs")).isEqualTo(Map.of("ACTION", "BLOCK"));
        assertThat(explainMs).isLessThan(2000L);

        // Move #480 -> #12 via batched position update
        ruleSets.moveRule(rsId, new MoveRuleRequest(createdUuids.get(479), "TO_POSITION", 12));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> afterMove = (List<Map<String, Object>>) ruleSets.openOrGetDraft(rsId).get("rules");
        assertThat(afterMove.get(11).get("uuid")).isEqualTo(createdUuids.get(479));

        // Atomic bulk actions on 50 rules at once: DEACTIVATE, SET_GROUP, DELETE
        List<String> batch50 = createdUuids.subList(0, 50);
        Map<String, Object> deactivated = ruleSets.bulkDraftAction(rsId, new BulkActionRequest(batch50, "DEACTIVATE", null));
        assertThat(deactivated.get("affectedCount")).isEqualTo(50);

        Map<String, Object> regrouped = ruleSets.bulkDraftAction(rsId, new BulkActionRequest(batch50, "SET_GROUP", "Archived Batch"));
        assertThat(regrouped.get("affectedCount")).isEqualTo(50);

        Map<String, Object> deleted = ruleSets.bulkDraftAction(rsId, new BulkActionRequest(batch50, "DELETE", null));
        assertThat(deleted.get("affectedCount")).isEqualTo(50);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> afterBulkDelete = (List<Map<String, Object>>) ((Map<String, Object>) deleted.get("draft")).get("rules");
        assertThat(afterBulkDelete).hasSize(450);
        assertThat(afterBulkDelete.get(449).get("position")).isEqualTo(450);
    }
}
