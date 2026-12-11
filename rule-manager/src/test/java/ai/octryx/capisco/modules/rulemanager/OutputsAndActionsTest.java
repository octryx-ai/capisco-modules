package ai.octryx.capisco.modules.rulemanager;

import ai.octryx.capisco.moduleapi.ModuleTenantKeyKind;
import ai.octryx.capisco.moduleapi.ModuleTenantScope;
import ai.octryx.capisco.moduleapi.TenantDirectory;
import ai.octryx.capisco.moduleapi.TenantInfo;
import ai.octryx.capisco.modules.rulemanager.module.RuleManagerExceptionHandler;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.CreateRuleSetRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.CreateTemplateRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.OptionInput;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.VariableInput;
import ai.octryx.capisco.modules.rulemanager.service.ValueListService;
import ai.octryx.capisco.modules.rulemanager.store.RuleManagerSchema;
import ai.octryx.capisco.modules.rulemanager.tenant.TenantAccess;
import ai.octryx.capisco.modules.rulemanager.web.RuleSetController;
import ai.octryx.capisco.modules.rulemanager.web.TemplateController;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OutputsAndActionsTest {

    private TemplateService templates;
    private RuleSetService ruleSets;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:rm_out_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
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
        RuleQualityService quality = new RuleQualityService(ruleSets, lists);

        mvc = MockMvcBuilders.standaloneSetup(
                        new TemplateController(templates),
                        new RuleSetController(ruleSets, quality, tenants))
                .setControllerAdvice(new RuleManagerExceptionHandler())
                .build();
    }

    @Test
    void enforcesSingleDecisionAsHttp422AndReturnsMeaningAndRankInWorkspace() throws Exception {
        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "card_auth", "Card Authorisation", "Generic decisioning", null,
                null, null, null, null,
                List.of(
                        new VariableInput("ACTION_CODE", "Action", null, "Decision", null,
                                "OUTPUT", "OPTION", null, true, null, null,
                                List.of(
                                        new OptionInput("0", "Frictionless", null, "PASS"),
                                        new OptionInput("1", "SCA", null, "CHECK"),
                                        new OptionInput("11", "strict SCA", null, "CHECK"),
                                        new OptionInput("2", "Decline", null, "STOP")),
                                "GLOBAL", null, null, null, "DECISION"),
                        new VariableInput("ALERT_FLAG", "Alert", null, "Decision", null,
                                "OUTPUT", "OPTION", null, false, null, null,
                                List.of(
                                        new OptionInput("0", "No", null, "NEUTRAL"),
                                        new OptionInput("1", "Yes", null, "CHECK")),
                                "GLOBAL", null, null, null, "OUTPUT"),
                        new VariableInput("HINT_NOTE", "Hint Note", null, "Decision", null,
                                "OUTPUT", "TEXT", null, false, null, null, null,
                                "GLOBAL", null, null, null, "HINT"))));
        long templateId = ((Number) tpl.get("id")).longValue();

        // Attempting to assign a second DECISION output must fail with HTTP 422
        mvc.perform(put("/api/rule-manager/templates/{id}/outputs/ALERT_FLAG/role", templateId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"outputRole": "DECISION"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.violations[0].field").value("outputRole"));

        // Reordering options and updating meanings persists rank 1..4
        mvc.perform(put("/api/rule-manager/templates/{id}/outputs/ACTION_CODE/options", templateId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                [
                                  {"techValue": "0", "label": "Frictionless", "meaning": "PASS"},
                                  {"techValue": "1", "label": "SCA", "meaning": "CHECK"},
                                  {"techValue": "11", "label": "strict SCA", "meaning": "CHECK"},
                                  {"techValue": "2", "label": "Decline", "meaning": "STOP"}
                                ]
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decisionVariable.techName").value("ACTION_CODE"))
                .andExpect(jsonPath("$.decisionVariable.options[2].label").value("strict SCA"))
                .andExpect(jsonPath("$.decisionVariable.options[2].meaning").value("CHECK"))
                .andExpect(jsonPath("$.decisionVariable.options[2].rank").value(3));

        // Workspace returns decisionVariable directly so UI never guesses or uses keyword heuristics
        Map<String, Object> rs = ruleSets.create(new CreateRuleSetRequest(
                "tenant-north", templateId, "Business Rules", null, false));
        long rsId = ((Number) rs.get("id")).longValue();

        mvc.perform(get("/api/rule-manager/rule-sets/{id}", rsId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decisionVariable.techName").value("ACTION_CODE"))
                .andExpect(jsonPath("$.decisionVariable.options[0].meaning").value("PASS"))
                .andExpect(jsonPath("$.decisionVariable.options[2].label").value("strict SCA"))
                .andExpect(jsonPath("$.decisionVariable.options[2].meaning").value("CHECK"))
                .andExpect(jsonPath("$.decisionVariable.options[3].meaning").value("STOP"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void existingTemplateWithoutRoleSuggestsSoleOptionOutputAndFlagsMissingMeanings() {
        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "legacy_free_existing", "Existing Template", null, null,
                null, null, null, null,
                List.of(new VariableInput("OUTCOME", "Outcome", null, "Decision", null,
                        "OUTPUT", "OPTION", null, true, null, null,
                        List.of(new OptionInput("A", "Tier A", null), new OptionInput("B", "Tier B", null))))));

        Map<String, Object> decision = (Map<String, Object>) tpl.get("decisionVariable");
        assertThat(decision).isNotNull();
        assertThat(decision.get("techName")).isEqualTo("OUTCOME");
        assertThat(decision.get("suggested")).isEqualTo(true);

        List<Map<String, Object>> opts = (List<Map<String, Object>>) decision.get("options");
        assertThat(opts.get(0).get("meaning")).isNull();
        assertThat(opts.get(0).get("effectiveMeaning")).isEqualTo("NEUTRAL");

        List<Map<String, Object>> checks = (List<Map<String, Object>>) tpl.get("outputChecks");
        assertThat(checks).anySatisfy(c -> assertThat(c.get("state")).isEqualTo("MISSING"));
    }
}
