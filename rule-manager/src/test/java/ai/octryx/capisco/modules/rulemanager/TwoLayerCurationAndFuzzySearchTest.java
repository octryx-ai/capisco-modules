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
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.TextValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.VariableRef;
import ai.octryx.capisco.modules.rulemanager.engine.FuzzySearch;
import ai.octryx.capisco.modules.rulemanager.module.RuleManagerExceptionHandler.ValidationException;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.CreateRuleSetRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.SaveRuleRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.BulkCurateRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.CreateFieldPackRequest;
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

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TwoLayerCurationAndFuzzySearchTest {

    private TemplateService templates;
    private ValueListService valueLists;
    private RuleSetService ruleSets;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:rm_curation_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        ModuleTenantScope scope = new ModuleTenantScope() {
            @Override public Optional<Set<String>> visibleTenantKeys(ModuleTenantKeyKind kind) { return Optional.empty(); }
            @Override public boolean unrestricted() { return true; }
        };
        TenantDirectory directory = () -> List.of(
                new TenantInfo(1L, "Tenant Alpha", null, Map.of(), "tenant-alpha"),
                new TenantInfo(2L, "Tenant Beta", null, Map.of(), "tenant-beta"));
        TenantAccess tenants = new TenantAccess(scope, directory);
        RuleManagerSchema schema = new RuleManagerSchema(ds);
        valueLists = new ValueListService(schema, tenants);
        templates = new TemplateService(schema, valueLists, tenants);
        ruleSets = new RuleSetService(schema, templates, valueLists, tenants);
    }

    @Test
    @SuppressWarnings("unchecked")
    void expertCuratesHiddenGlobalRestrictedAndFieldPacksPerTenant() {
        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "enterprise_catalog", "Enterprise Catalog", "2-layer curation test", null,
                null, null, null, null,
                List.of(
                        new VariableInput("MERCHANT", "Merchant", null, "Merchant", null,
                                "INPUT", "TEXT", null, false, null, null, null, "GLOBAL", null, null, null),
                        new VariableInput("RAW_DEBUG_COL", "Raw Debug Col", null, "Uncurated", null,
                                "INPUT", "TEXT", null, false, null, null, null, "HIDDEN", null, null, null),
                        new VariableInput("LOYALTY_TIER", "Loyalty Tier", null, "Customer", null,
                                "INPUT", "TEXT", null, false, null, null, null, "RESTRICTED", null, null, List.of("tenant-alpha")),
                        new VariableInput("VELOCITY_7D", "Velocity 7d", null, "Velocity", null,
                                "INPUT", "NUMBER", null, false, null, null, null, "HIDDEN", null, null, null),
                        new VariableInput("DECISION", "Decision", null, "Decision", null,
                                "OUTPUT", "OPTION", null, true, null, null,
                                List.of(new OptionInput("ALLOW", "Allow", null), new OptionInput("BLOCK", "Block", null)),
                                "GLOBAL", null, null, null))));
        long templateId = ((Number) tpl.get("id")).longValue();

        // Find VELOCITY_7D id, create a Field Pack, bulk-curate VELOCITY_7D into RESTRICTED + Pack, assign Pack to tenant-beta
        List<Map<String, Object>> allVars = (List<Map<String, Object>>) tpl.get("variables");
        long velId = allVars.stream()
                .filter(v -> "VELOCITY_7D".equals(v.get("techName")))
                .map(v -> ((Number) v.get("id")).longValue())
                .findFirst().orElseThrow();

        Map<String, Object> pack = templates.createFieldPack(templateId, new CreateFieldPackRequest(
                "Velocity Plus", "Advanced velocity signals", List.of(), List.of("tenant-beta")));
        long packId = ((Number) pack.get("id")).longValue();

        templates.bulkCurate(templateId, new BulkCurateRequest(
                List.of(velId), "RESTRICTED", "Velocity", null, null, null, null, null, packId, null));

        // Preview as tenant-alpha: sees MERCHANT, DECISION (GLOBAL) + LOYALTY_TIER (direct); NOT RAW_DEBUG_COL or VELOCITY_7D
        Map<String, Object> alphaPreview = templates.previewForTenant(templateId, "tenant-alpha");
        List<String> alphaTechs = ((List<Map<String, Object>>) alphaPreview.get("variables")).stream()
                .map(v -> String.valueOf(v.get("techName"))).toList();
        assertThat(alphaTechs).containsExactlyInAnyOrder("MERCHANT", "DECISION", "LOYALTY_TIER");

        // Preview as tenant-beta: sees MERCHANT, DECISION (GLOBAL) + VELOCITY_7D (via Field Pack); NOT LOYALTY_TIER or RAW_DEBUG_COL
        Map<String, Object> betaPreview = templates.previewForTenant(templateId, "tenant-beta");
        List<String> betaTechs = ((List<Map<String, Object>>) betaPreview.get("variables")).stream()
                .map(v -> String.valueOf(v.get("techName"))).toList();
        assertThat(betaTechs).containsExactlyInAnyOrder("MERCHANT", "DECISION", "VELOCITY_7D");

        // Backend enforcement: tenant-beta rule set CANNOT save a rule using tenant-alpha's LOYALTY_TIER or HIDDEN RAW_DEBUG_COL
        Map<String, Object> betaRs = ruleSets.create(new CreateRuleSetRequest(
                "tenant-beta", templateId, "Beta Screening", null, false));
        long betaRsId = ((Number) betaRs.get("id")).longValue();

        CanonicalRule forbiddenRule = new CanonicalRule(
                "Try unauthorized field", null, 1, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("LOYALTY_TIER", "TEXT", null),
                        "EQUALS", false, new TextValue(List.of("GOLD")))),
                List.of(new CanonicalAction(new VariableRef("DECISION", "OPTION", null),
                        new EntryValue(true, List.of(new EntryValue.Entry(null, "ALLOW"))))),
                List.of());

        assertThatThrownBy(() -> ruleSets.addRule(betaRsId, new SaveRuleRequest(forbiddenRule, null, null)))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("LOYALTY_TIER");

        // Allowed for tenant-alpha + usage impact check detects it!
        Map<String, Object> alphaRs = ruleSets.create(new CreateRuleSetRequest(
                "tenant-alpha", templateId, "Alpha Screening", null, false));
        long alphaRsId = ((Number) alphaRs.get("id")).longValue();
        ruleSets.addRule(alphaRsId, new SaveRuleRequest(forbiddenRule, null, null));

        Map<String, Object> usage = templates.variableUsage(templateId, "LOYALTY_TIER", "tenant-alpha");
        assertThat(usage.get("inUse")).isEqualTo(true);
    }

    @Test
    void deepFuzzySearchFindsHausInRuleNameInlineValueAndReferencedListPlusTypos() {
        // Direct fuzzy engine checks (diacritics + transposition typo)
        assertThat(FuzzySearch.scoreToken("haus", "Hausbau GmbH")).isGreaterThan(80);
        assertThat(FuzzySearch.scoreToken("huas", "Hausbau GmbH")).isGreaterThan(55);
        assertThat(FuzzySearch.scoreToken("munchen", "Filiale München Ost")).isGreaterThan(80);

        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "fuzzy_tpl", "Fuzzy Template", null, null, null, null, null, null,
                List.of(
                        new VariableInput("MERCHANT", "Merchant Name", null, "Merchant", null,
                                "INPUT", "TEXT", null, false, null, null, null),
                        new VariableInput("CITY", "City", null, "Geo", null,
                                "INPUT", "TEXT", null, false, null, null, null),
                        new VariableInput("DECISION", "Decision", null, "Decision", null,
                                "OUTPUT", "OPTION", null, true, null, null,
                                List.of(new OptionInput("ALLOW", "Allow", null), new OptionInput("BLOCK", "Block", null))))));
        long templateId = ((Number) tpl.get("id")).longValue();

        Map<String, Object> list = valueLists.create(new CreateListRequest(
                "tenant-alpha", "Hospitality Allowlist", "Trusted venues", "WILDCARD", null, null,
                List.of("Cafe Zentral", "Gasthaus *Nord", "Hotel Berg"), null));
        long listId = ((Number) list.get("id")).longValue();

        Map<String, Object> rs = ruleSets.create(new CreateRuleSetRequest(
                "tenant-alpha", templateId, "Searchable Rules", null, false));
        long rsId = ((Number) rs.get("id")).longValue();

        // Rule 1: "Haus" in rule NAME
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Haus-Regel Standard", null, 1, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("CITY", "TEXT", null),
                        "EQUALS", false, new TextValue(List.of("München")))),
                List.of(new CanonicalAction(new VariableRef("DECISION", "OPTION", null),
                        new EntryValue(true, List.of(new EntryValue.Entry(null, "ALLOW"))))),
                List.of()), null, null));

        // Rule 2: "Haus" inside an INLINE CONDITION VALUE
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Block high risk contractor", null, 2, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                        "EQUALS", false, new TextValue(List.of("Nordbau AG", "Hausbau GmbH")))),
                List.of(new CanonicalAction(new VariableRef("DECISION", "OPTION", null),
                        new EntryValue(true, List.of(new EntryValue.Entry(null, "BLOCK"))))),
                List.of()), null, null));

        // Rule 3: "Haus" ONLY inside a REFERENCED MANAGED LIST ("Gasthaus *Nord")
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Hospitality list check", null, 3, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                        "IN_LIST", false, new ListRefValue(listId, "Hospitality Allowlist"))),
                List.of(new CanonicalAction(new VariableRef("DECISION", "OPTION", null),
                        new EntryValue(true, List.of(new EntryValue.Entry(null, "ALLOW"))))),
                List.of()), null, null));

        // Rule 4: unrelated
        ruleSets.addRule(rsId, new SaveRuleRequest(new CanonicalRule(
                "Unrelated airline rule", null, 4, true, false, false,
                List.of(new CanonicalCondition(new VariableRef("MERCHANT", "TEXT", null),
                        "EQUALS", false, new TextValue(List.of("SkyAir")))),
                List.of(new CanonicalAction(new VariableRef("DECISION", "OPTION", null),
                        new EntryValue(true, List.of(new EntryValue.Entry(null, "ALLOW"))))),
                List.of()), null, null));

        // Searching "haus" finds Rules 1, 2, AND 3 (not 4)!
        List<Map<String, Object>> hausHits = ruleSets.searchRules(rsId, "haus");
        assertThat(hausHits).extracting(m -> m.get("name"))
                .containsExactlyInAnyOrder("Haus-Regel Standard", "Block high risk contractor", "Hospitality list check");

        // Typo search "huas" ALSO finds Rules 1 and 2!
        List<Map<String, Object>> typoHits = ruleSets.searchRules(rsId, "huas");
        assertThat(typoHits).extracting(m -> m.get("name"))
                .contains("Haus-Regel Standard", "Block high risk contractor");

        // Diacritic-insensitive search "munchen" finds Rule 1!
        List<Map<String, Object>> umlautHits = ruleSets.searchRules(rsId, "munchen");
        assertThat(umlautHits).extracting(m -> m.get("name")).containsExactly("Haus-Regel Standard");

        // List fuzzy search for "haus" finds the list via its entry "Gasthaus *Nord"
        List<Map<String, Object>> listHits = valueLists.fuzzySearch("tenant-alpha", "haus");
        assertThat(listHits).hasSize(1);
        assertThat(listHits.get(0).get("name")).isEqualTo("Hospitality Allowlist");
    }
}
