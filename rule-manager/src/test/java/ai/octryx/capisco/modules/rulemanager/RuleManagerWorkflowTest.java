package ai.octryx.capisco.modules.rulemanager;

import ai.octryx.capisco.moduleapi.CapiscoModuleDescriptor;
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
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.VariableRef;
import ai.octryx.capisco.modules.rulemanager.engine.RuleEvaluator;
import ai.octryx.capisco.modules.rulemanager.module.RuleManagerModule;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.CreateRuleSetRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.MoveRuleRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.ReviewRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.SaveRuleRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.CreateTestCaseRequest;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RuleManagerWorkflowTest {

    private Optional<Set<String>> visibleTenants;
    private TemplateService templates;
    private ValueListService valueLists;
    private RuleSetService ruleSets;
    private SimulationService simulation;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:rm_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        visibleTenants = Optional.empty();
        ModuleTenantScope scope = new ModuleTenantScope() {
            @Override
            public Optional<Set<String>> visibleTenantKeys(ModuleTenantKeyKind kind) {
                return visibleTenants;
            }

            @Override
            public boolean unrestricted() {
                return visibleTenants.isEmpty();
            }
        };
        TenantDirectory directory = () -> List.of(
                new TenantInfo(1L, "Tenant Alpha", null, Map.of(), "tenant-alpha"),
                new TenantInfo(2L, "Tenant Beta", null, Map.of(), "tenant-beta"));

        TenantAccess tenantAccess = new TenantAccess(scope, directory);
        RuleManagerSchema schema = new RuleManagerSchema(ds);
        valueLists = new ValueListService(schema, tenantAccess);
        templates = new TemplateService(schema, valueLists, tenantAccess);
        ruleSets = new RuleSetService(schema, templates, valueLists, tenantAccess);
        simulation = new SimulationService(schema, ruleSets, new RuleEvaluator(), tenantAccess);

        authenticate("alice");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void serviceLoaderDiscoversRuleManagerDescriptor() {
        List<CapiscoModuleDescriptor> found = ServiceLoader.load(CapiscoModuleDescriptor.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        assertThat(found).anySatisfy(d -> {
            assertThat(d).isInstanceOf(RuleManagerModule.class);
            assertThat(d.getId()).isEqualTo("rule-manager");
            assertThat(d.getUiBundlePath()).isEqualTo("/module-ui/rule-manager/bundle.js");
            assertThat(d.getApiPathPrefixes()).containsExactly("/api/rule-manager");
            assertThat(d.getMachineApiPathPrefixes()).containsExactly("/api/rule-manager/runtime");
        });
    }

    @Test
    void endToEndTemplateWildcardListDraftFourEyesDebuggerAndRuntimeSnapshot() {
        // 1. Create a generic template with typed INPUT + OPTION OUTPUT variables
        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "generic_decisions", "Generic Decisions", "Order screening", "Demo template",
                null, null, null, null,
                List.of(
                        new VariableInput("MERCHANT_NAME", "Merchant Name", "Counterparty name", "Merchant", null,
                                "INPUT", "TEXT", null, false, null, null, null),
                        new VariableInput("AMOUNT", "Amount", "Transaction amount", "Payment", "EUR",
                                "INPUT", "NUMBER", null, false, null, null, null),
                        new VariableInput("ACTION", "Decision Action", "Final action", "Decision", null,
                                "OUTPUT", "OPTION", null, true, null, null, List.of(
                                        new OptionInput("ALLOW", "Allow", "#16a34a"),
                                        new OptionInput("REVIEW", "Manual Review", "#d97706"),
                                        new OptionInput("BLOCK", "Block", "#dc2626"))))));
        long templateId = ((Number) tpl.get("id")).longValue();

        // 2. Create a wildcard value list scoped to non-numeric native Capisco tenant key "tenant-alpha"
        Map<String, Object> list = valueLists.create(new CreateListRequest(
                "tenant-alpha", "Trusted Subscriptions", "Wildcard allowlist", "WILDCARD", null, null,
                List.of("Example Corp., Ltd.", "STREAMING *PLUS", "PARTNER-###"), null));
        long listId = ((Number) list.get("id")).longValue();

        // 3. Create rule set with four-eyes enabled
        Map<String, Object> rs = ruleSets.create(new CreateRuleSetRequest(
                "tenant-alpha", templateId, "Card Screening", "Primary decision tree", true));
        long rsId = ((Number) rs.get("id")).longValue();

        // 4. Add two rules in draft: #1 wildcard allowlist, #2 high-amount block
        CanonicalRule allowRule = new CanonicalRule(
                "Trusted merchant allowlist", "Allow trusted partners", 10, true, false, false,
                List.of(new CanonicalCondition(
                        new VariableRef("MERCHANT_NAME", "TEXT", null),
                        "IN_LIST", false, new ListRefValue(listId, "Trusted Subscriptions"))),
                List.of(new CanonicalAction(
                        new VariableRef("ACTION", "OPTION", null),
                        new EntryValue(true, List.of(new EntryValue.Entry(null, "ALLOW"))))),
                List.of());

        CanonicalRule blockHighAmount = new CanonicalRule(
                "High amount block", "Block amounts >= 1000", 20, true, false, false,
                List.of(new CanonicalCondition(
                        new VariableRef("AMOUNT", "NUMBER", null),
                        "GREATER_OR_EQUAL", false,
                        new NumberValue(List.of(new NumberValue.Range(new BigDecimal("1000"), null))))),
                List.of(new CanonicalAction(
                        new VariableRef("ACTION", "OPTION", null),
                        new EntryValue(true, List.of(new EntryValue.Entry(null, "BLOCK"))))),
                List.of());

        ruleSets.addRule(rsId, new SaveRuleRequest(allowRule, null, null));
        Map<String, Object> draft = ruleSets.addRule(rsId, new SaveRuleRequest(blockHighAmount, null, null));
        long draftId = ((Number) draft.get("id")).longValue();

        // 5. Debug single record against open draft: both rules match -> #1 decides, #2 shadowed, wildcard pattern shown
        Map<String, Object> trace = simulation.explain(new ExplainRequest(
                rsId, null, draftId, null,
                Map.of("MERCHANT_NAME", "streaming music plus", "AMOUNT", "2500")));

        assertThat(trace.get("outputs")).isEqualTo(Map.of("ACTION", "ALLOW"));
        assertThat(trace.get("firedCount")).isEqualTo(2);
        assertThat(trace.get("shadowedCount")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> traceRules = (List<Map<String, Object>>) trace.get("rules");
        assertThat(traceRules.get(0).get("actionsApplied")).isEqualTo(true);
        assertThat(traceRules.get(0).get("listMatches").toString()).contains("STREAMING *PLUS");
        assertThat(traceRules.get(1).get("shadowed")).isEqualTo(true);

        // 6. Add regression test cases & run against draft
        simulation.createTestCase(rsId, new CreateTestCaseRequest(
                "Trusted partner allowed", "Wildcard hit",
                Map.of("MERCHANT_NAME", "PARTNER-042", "AMOUNT", "1500"),
                "ACTION", "ALLOW"));
        simulation.createTestCase(rsId, new CreateTestCaseRequest(
                "Untrusted high amount blocked", "Falls through to rule 2",
                Map.of("MERCHANT_NAME", "Unknown Store", "AMOUNT", "1500"),
                "ACTION", "BLOCK"));

        Map<String, Object> testRun = simulation.runTestCases(rsId, null, draftId);
        assertThat(testRun.get("total")).isEqualTo(2);
        assertThat(testRun.get("passed")).isEqualTo(2);
        assertThat(testRun.get("failed")).isEqualTo(0);

        // 7. Publish (as alice) -> four-eyes blocks alice from self-activating, bob activates!
        Map<String, Object> pub = ruleSets.publish(rsId);
        long pubId = ((Number) pub.get("id")).longValue();
        assertThat(pub.get("status")).isEqualTo("READY_FOR_REVIEW");

        assertThatThrownBy(() -> ruleSets.activatePublication(pubId, new ReviewRequest("self-approve")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Four-eyes");

        authenticate("bob");
        Map<String, Object> activated = ruleSets.activatePublication(pubId, new ReviewRequest("Verified test suite"));
        assertThat(activated.get("status")).isEqualTo("ACTIVATED");

        // 8. Runtime v1 snapshot exports rules + wildcard list match_mode for rule-engine-oss
        Map<String, Object> snapshot = ruleSets.runtimeSnapshot(rsId);
        assertThat(snapshot.get("tenantId")).isEqualTo("tenant-alpha");
        assertThat(snapshot.get("versionNumber")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> wireLists = (List<Map<String, Object>>) snapshot.get("lists");
        assertThat(wireLists).hasSize(1);
        assertThat(wireLists.get(0).get("match_mode")).isEqualTo("wildcard");

        // 9. Duplicate & reorder rule in a new draft -> verify diff detects ADDED + MOVED
        Map<String, Object> draft2 = ruleSets.openOrGetDraft(rsId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> draft2Rules = (List<Map<String, Object>>) draft2.get("rules");
        String firstUuid = (String) draft2Rules.get(0).get("uuid");
        ruleSets.duplicateRule(rsId, firstUuid);
        ruleSets.moveRule(rsId, new MoveRuleRequest(firstUuid, "TO_POSITION", 3));

        var diff = ruleSets.diff(rsId, pubId, null, true);
        assertThat(diff.addedCount()).isEqualTo(1);
        assertThat(diff.movedCount()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void tenantIsolationFailsClosedAcrossStringTenantKeys() {
        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "iso_tpl", "Isolation Template", null, null, null, null, null, null,
                List.of(new VariableInput("COUNTRY", "Country", null, null, null, "INPUT", "TEXT", null, false, null, null, null))));
        long templateId = ((Number) tpl.get("id")).longValue();

        Map<String, Object> alphaRs = ruleSets.create(new CreateRuleSetRequest(
                "tenant-alpha", templateId, "Alpha Rules", null, false));
        long alphaId = ((Number) alphaRs.get("id")).longValue();

        // Restrict caller to tenant-beta
        visibleTenants = Optional.of(Set.of("tenant-beta"));
        assertThat(ruleSets.list(null, false)).isEmpty();
        assertThatThrownBy(() -> ruleSets.getWorkspace(alphaId))
                .isInstanceOf(AccessDeniedException.class);

        // Empty tenant scope sees nothing (fail closed)
        visibleTenants = Optional.of(Set.of());
        assertThat(ruleSets.list(null, false)).isEmpty();
    }

    @Test
    void restoresHistoricalPublicationAsDraftAndReportsListUsage() {
        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "rollback_tpl", "Rollback Template", null, null, null, null, null, null,
                List.of(
                        new VariableInput("MERCHANT", "Merchant", null, null, null, "INPUT", "TEXT", null, false, null, null, null),
                        new VariableInput("ACTION", "Action", null, null, null, "OUTPUT", "OPTION", null, true, null, null,
                                List.of(new OptionInput("ALLOW", "Allow", null), new OptionInput("BLOCK", "Block", null))))));
        long templateId = ((Number) tpl.get("id")).longValue();
        long listId = ((Number) valueLists.create(new CreateListRequest(
                "tenant-alpha", "Partner List", null, "WILDCARD", null, null,
                List.of("PARTNER-*"), null)).get("id")).longValue();
        long rsId = ((Number) ruleSets.create(new CreateRuleSetRequest(
                "tenant-alpha", templateId, "Rollback Rules", null, false)).get("id")).longValue();

        CanonicalRule v1Rule = new CanonicalRule(
                "V1 Allow Partners", null, 1, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                        "IN_LIST", false, new ListRefValue(listId, "Partner List"))),
                List.of(new CanonicalAction(new VariableRef("ACTION", "OPTION", null),
                        new EntryValue(true, List.of(new EntryValue.Entry(null, "ALLOW"))))),
                List.of(), "2027-06-01");
        ruleSets.addRule(rsId, new SaveRuleRequest(v1Rule, null, null));

        // Usage shows 0 active, 1 draft before publish
        Map<String, Object> usageBefore = valueLists.usage(listId);
        assertThat(usageBefore.get("activeRuleCount")).isEqualTo(0);
        assertThat(usageBefore.get("draftRuleCount")).isEqualTo(1);

        // Publish v1 (auto-activated because fourEyes=false)
        Map<String, Object> pub1 = ruleSets.publish(rsId);
        long pub1Id = ((Number) pub1.get("id")).longValue();
        assertThat(valueLists.usage(listId).get("activeRuleCount")).isEqualTo(1);

        // Create v2 with an extra rule and publish v2
        ruleSets.openOrGetDraft(rsId);
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "V2 Extra Block", null, 2, true, false, false,
                List.of(),
                List.of(new CanonicalAction(new VariableRef("ACTION", "OPTION", null),
                        new EntryValue(true, List.of(new EntryValue.Entry(null, "BLOCK"))))),
                List.of()), null, null));
        ruleSets.publish(rsId);

        // Restore v1 as a new draft -> draft has exactly the 1 v1 rule (including reviewBy!)
        Map<String, Object> restoredDraft = ruleSets.restorePublicationAsDraft(rsId, pub1Id);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> restoredRules = (List<Map<String, Object>>) restoredDraft.get("rules");
        assertThat(restoredRules).hasSize(1);
        assertThat(restoredRules.get(0).get("name")).isEqualTo("V1 Allow Partners");
        CanonicalRule restoredCanonical = (CanonicalRule) restoredRules.get(0).get("rule");
        assertThat(restoredCanonical.reviewBy()).isEqualTo("2027-06-01");
    }

    private static void authenticate(String username) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(username, "n/a", List.of()));
    }
}
