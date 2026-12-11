package ai.octryx.capisco.modules.rulemanager;

import ai.octryx.capisco.moduleapi.ModuleTenantKeyKind;
import ai.octryx.capisco.moduleapi.ModuleTenantScope;
import ai.octryx.capisco.moduleapi.TenantDirectory;
import ai.octryx.capisco.moduleapi.TenantInfo;
import ai.octryx.capisco.modules.rulemanager.engine.RuleEvaluator;
import ai.octryx.capisco.modules.rulemanager.module.RuleManagerExceptionHandler;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService;
import ai.octryx.capisco.modules.rulemanager.service.ValueListService;
import ai.octryx.capisco.modules.rulemanager.store.RuleManagerSchema;
import ai.octryx.capisco.modules.rulemanager.tenant.TenantAccess;
import ai.octryx.capisco.modules.rulemanager.web.RuleSetController;
import ai.octryx.capisco.modules.rulemanager.web.RuntimeController;
import ai.octryx.capisco.modules.rulemanager.web.SimulationController;
import ai.octryx.capisco.modules.rulemanager.web.TemplateController;
import ai.octryx.capisco.modules.rulemanager.web.ValueListController;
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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RuleManagerControllerTest {

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:rm_mvc_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        ModuleTenantScope scope = new ModuleTenantScope() {
            @Override public Optional<Set<String>> visibleTenantKeys(ModuleTenantKeyKind kind) { return Optional.empty(); }
            @Override public boolean unrestricted() { return true; }
        };
        TenantDirectory directory = () -> List.of(
                new TenantInfo(10L, "Acme Org", null, Map.of(), "acme-org"));
        TenantAccess tenants = new TenantAccess(scope, directory);
        RuleManagerSchema schema = new RuleManagerSchema(ds);
        ValueListService lists = new ValueListService(schema, tenants);
        TemplateService templates = new TemplateService(schema, lists, tenants);
        RuleSetService ruleSets = new RuleSetService(schema, templates, lists, tenants);
        RuleQualityService quality = new RuleQualityService(ruleSets, lists);
        SimulationService simulation = new SimulationService(schema, ruleSets, new RuleEvaluator(), tenants);

        mvc = MockMvcBuilders.standaloneSetup(
                        new TemplateController(templates),
                        new ValueListController(lists),
                        new RuleSetController(ruleSets, quality, tenants),
                        new SimulationController(simulation),
                        new RuntimeController(ruleSets, simulation))
                .setControllerAdvice(new RuleManagerExceptionHandler())
                .build();
    }

    @Test
    void restEndpointsHandleTemplatesWildcardListsRuleSetsAndExplain() throws Exception {
        mvc.perform(get("/api/rule-manager/tenants"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].key").value("acme-org"));

        mvc.perform(post("/api/rule-manager/lists/test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "matchMode": "WILDCARD",
                                  "values": ["Example, Inc.", "PAYPAL *VIDEO*"],
                                  "value": "paypal *video stream"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matched").value(true))
                .andExpect(jsonPath("$.matchedEntry").value("PAYPAL *VIDEO*"))
                .andExpect(jsonPath("$.matchMode").value("WILDCARD"));

        mvc.perform(post("/api/rule-manager/templates")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Payment Screening",
                                  "purpose": "Generic payment decisioning",
                                  "variables": [
                                    {"techName": "MERCHANT", "name": "Merchant", "ioType": "INPUT", "valueType": "TEXT"},
                                    {"techName": "DECISION", "name": "Decision", "ioType": "OUTPUT", "valueType": "OPTION",
                                     "options": [{"techValue": "ALLOW", "label": "Allow"}, {"techValue": "BLOCK", "label": "Block"}]}
                                  ]
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(1));

        mvc.perform(post("/api/rule-manager/rule-sets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId": "acme-org", "templateId": 1, "name": "Primary Rules", "fourEyes": false}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tenantId").value("acme-org"));

        // Invalid rule payload (missing actions) -> 422 VALIDATION_FAILED
        mvc.perform(post("/api/rule-manager/rule-sets/1/draft/rules")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rule": {"name": "Empty rule", "active": true, "conditions": [], "actions": [], "scores": []}}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));

        // Valid rule with polymorphic TextValue + EntryValue -> 201, publish, explain, runtime snapshot
        mvc.perform(post("/api/rule-manager/rule-sets/1/draft/rules")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "rule": {
                                    "name": "Block suspicious pattern",
                                    "conditions": [{
                                      "variable": {"techName": "MERCHANT", "type": "TEXT"},
                                      "operator": "MATCHES",
                                      "value": {"kind": "text", "values": ["SCAM*"]}
                                    }],
                                    "actions": [{
                                      "variable": {"techName": "DECISION", "type": "OPTION"},
                                      "value": {"kind": "entry", "option": true, "entries": [{"techValue": "BLOCK"}]}
                                    }]
                                  }
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.rules[0].name").value("Block suspicious pattern"));

        mvc.perform(post("/api/rule-manager/rule-sets/1/publish"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVATED"));

        mvc.perform(post("/api/rule-manager/simulation/explain")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"ruleSetId": 1, "values": {"MERCHANT": "scam shop 99"}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outputs.DECISION").value("BLOCK"))
                .andExpect(jsonPath("$.decidedBy.name").value("Block suspicious pattern"));

        mvc.perform(get("/api/rule-manager/runtime/v1/rule-sets/1/snapshot"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value("acme-org"))
                .andExpect(jsonPath("$.versionNumber").value(1));
    }
}
