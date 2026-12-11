package ai.octryx.capisco.modules.rulemanager;

import ai.octryx.capisco.moduleapi.ModuleDataAccess;
import ai.octryx.capisco.moduleapi.ModuleDataSourceBinding;
import ai.octryx.capisco.moduleapi.ModuleDataSourceNotBoundException;
import ai.octryx.capisco.moduleapi.ModuleDataSources;
import ai.octryx.capisco.moduleapi.ModuleRowHandler;
import ai.octryx.capisco.moduleapi.ModuleRowMapper;
import ai.octryx.capisco.moduleapi.ModuleTenantKeyKind;
import ai.octryx.capisco.moduleapi.ModuleTenantScope;
import ai.octryx.capisco.moduleapi.TenantDirectory;
import ai.octryx.capisco.moduleapi.TenantInfo;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.CanonicalAction;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.CanonicalCondition;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.EntryValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.NumberValue;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule.VariableRef;
import ai.octryx.capisco.modules.rulemanager.engine.RuleEvaluator;
import ai.octryx.capisco.modules.rulemanager.module.RuleManagerModule;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.CreateRuleSetRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.SaveRuleRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.ExplainRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.ReplayRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.SampleEventRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.TelemetryRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.CreateTemplateRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.OptionInput;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.RefreshColumnsRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.UpdateTemplateRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.VariableInput;
import ai.octryx.capisco.modules.rulemanager.service.ValueListService;
import ai.octryx.capisco.modules.rulemanager.store.RuleManagerSchema;
import ai.octryx.capisco.modules.rulemanager.tenant.TenantAccess;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TemplateSqlAndSampleEventsTest {

    private JdbcDataSource ds;
    private TemplateService templates;
    private RuleSetService ruleSets;
    private SimulationService simulation;
    private long templateId;
    private long ruleSetId;

    @BeforeEach
    void setUp() throws Exception {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:rm_sql_evt_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        // External sample table for multi-tenant SQL tests
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE ext_events (
                        event_id    VARCHAR(64) PRIMARY KEY,
                        tenant_id   VARCHAR(64) NOT NULL,
                        region_code VARCHAR(32),
                        metric_val  NUMERIC(12, 2),
                        channel     VARCHAR(32)
                    )
                    """);
            st.execute("INSERT INTO ext_events VALUES ('E-101', 'tenant-north', 'EU', 1200.50, 'WEB')");
            st.execute("INSERT INTO ext_events VALUES ('E-102', 'tenant-north', 'US', 80.00, 'API')");
            st.execute("INSERT INTO ext_events VALUES ('E-201', 'tenant-south', 'APAC', 9500.00, 'MOBILE')");
        }

        ModuleTenantScope scope = new ModuleTenantScope() {
            @Override public Optional<Set<String>> visibleTenantKeys(ModuleTenantKeyKind kind) { return Optional.empty(); }
            @Override public boolean unrestricted() { return true; }
        };
        TenantDirectory directory = () -> List.of(
                new TenantInfo(1L, "Tenant North", null, Map.of(), "tenant-north"),
                new TenantInfo(2L, "Tenant South", null, Map.of(), "tenant-south"));
        TenantAccess tenants = new TenantAccess(scope, directory);
        RuleManagerSchema schema = new RuleManagerSchema(ds);
        ValueListService lists = new ValueListService(schema, tenants);
        templates = new TemplateService(schema, lists, tenants);
        ruleSets = new RuleSetService(schema, templates, lists, tenants);
        simulation = new SimulationService(schema, ruleSets, new RuleEvaluator(), tenants);

        NamedParameterJdbcTemplate extJdbc = new NamedParameterJdbcTemplate(ds);
        ModuleDataAccess access = new ModuleDataAccess() {
            @Override public <T> List<T> query(String sql, Map<String, ?> p, ModuleRowMapper<T> m) { return List.of(); }
            @Override public void forEachRow(String sql, Map<String, ?> p, ModuleRowHandler h) {}
            @Override @SuppressWarnings("unchecked")
            public List<Map<String, Object>> rows(String sql, Map<String, ?> parameters) {
                return extJdbc.queryForList(sql, (Map<String, Object>) parameters);
            }
            @Override public <T> T value(String sql, Map<String, ?> p, Class<T> t) { return null; }
        };
        ModuleDataSources mockDs = new ModuleDataSources() {
            @Override
            public ModuleDataSourceBinding require(String needKey) {
                return find(needKey).orElseThrow(() -> new ModuleDataSourceNotBoundException(needKey, "Unbound"));
            }
            @Override
            public Optional<ModuleDataSourceBinding> find(String needKey) {
                if (RuleManagerModule.COLUMN_DATA.equals(needKey) || RuleManagerModule.EVENT_DATA.equals(needKey)) {
                    return Optional.of(new ModuleDataSourceBinding(needKey, "analytics-db", "PUBLIC",
                            new ModuleDataSourceBinding.Accessors() {
                                @Override public ModuleDataAccess tenantScoped() { return access; }
                                @Override public ModuleDataAccess unfiltered(String reason) { return access; }
                            }));
                }
                return Optional.empty();
            }
        };
        templates.setDataSources(mockDs);
        simulation.setDataSources(mockDs);

        Map<String, Object> tpl = templates.create(new CreateTemplateRequest(
                "generic_events", "Generic Events", "Testing SQL & Events", null,
                null, null, null, null,
                List.of(
                        new VariableInput("METRIC_VAL", "Metric Value", null, "Metrics", null,
                                "INPUT", "TEXT", null, false, null, null, null),
                        new VariableInput("DECISION", "Decision", null, "Decision", null,
                                "OUTPUT", "OPTION", null, true, null, null,
                                List.of(
                                        new OptionInput("PASS", "Pass", null, "PASS"),
                                        new OptionInput("STOP", "Stop", null, "STOP")),
                                "GLOBAL", null, null, null, "DECISION"))));
        templateId = ((Number) tpl.get("id")).longValue();

        Map<String, Object> rs = ruleSets.create(new CreateRuleSetRequest(
                "tenant-north", templateId, "North Rules", null, false));
        ruleSetId = ((Number) rs.get("id")).longValue();
        ruleSets.openOrGetDraft(ruleSetId);
        ruleSets.addRule(ruleSetId, new SaveRuleRequest(
                new CanonicalRule("High Metric Stop", null, 1, true, false, false,
                        List.of(new CanonicalCondition(new VariableRef("METRIC_VAL", "NUMBER", null), "GREATER_THAN", false,
                                new NumberValue(List.of(new NumberValue.Range(new BigDecimal("500"), null))))),
                        List.of(new CanonicalAction(new VariableRef("DECISION", "OPTION", null),
                                new EntryValue(true, List.of(new EntryValue.Entry(null, "STOP"))))),
                        List.of()),
                null, null));
        ruleSets.publish(ruleSetId, new RuleSetService.PublishRequest("Initial"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void editVariableChangesTypeAndCustomOptionsAndBatchImportsHiddenFields() {
        // Fix initially wrong type: METRIC_VAL TEXT -> NUMBER
        Map<String, Object> updated = templates.updateVariable(templateId, "METRIC_VAL",
                new VariableInput("METRIC_VAL", "Metric Amount", "Corrected numeric field", "Metrics", "EUR",
                        "INPUT", "NUMBER", null, false, null, null, null, "GLOBAL", null, null, null, null));
        List<Map<String, Object>> vars = (List<Map<String, Object>>) updated.get("variables");
        Map<String, Object> metric = vars.stream()
                .filter(v -> "METRIC_VAL".equals(v.get("techName"))).findFirst().orElseThrow();
        assertThat(metric.get("valueType")).isEqualTo("NUMBER");
        assertThat(metric.get("unit")).isEqualTo("EUR");
        assertThat(metric.get("name")).isEqualTo("Metric Amount");

        // Switch to OPTION with own custom values
        templates.updateVariable(templateId, "METRIC_VAL",
                new VariableInput("METRIC_VAL", "Metric Tier", null, "Metrics", null,
                        "INPUT", "OPTION", null, false, null, null,
                        List.of(new OptionInput("LOW", "Low", null), new OptionInput("HIGH", "High", null)),
                        "GLOBAL", null, null, null, null));
        Map<String, Object> afterOpt = templates.get(templateId);
        Map<String, Object> tier = ((List<Map<String, Object>>) afterOpt.get("variables")).stream()
                .filter(v -> "METRIC_VAL".equals(v.get("techName"))).findFirst().orElseThrow();
        assertThat(tier.get("valueType")).isEqualTo("OPTION");
        assertThat((List<?>) tier.get("options")).hasSize(2);

        // Batch import columns (existing METRIC_VAL skipped, new columns added as HIDDEN)
        Map<String, Object> imp = templates.importVariables(templateId, List.of(
                new VariableInput("METRIC_VAL", "Duplicate", null, null, null, "INPUT", "NUMBER", null, false, null, null, null),
                new VariableInput("CUSTOM_FLAG", "Custom Flag", null, "Custom", null, "INPUT", "TEXT", null, false, null, null, null)));
        assertThat(imp.get("added")).isEqualTo(1);
        assertThat(imp.get("skipped")).isEqualTo(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void multiTenantParameterizedSqlDiscoversColumnsAndPowersSimulationReplayAndLookup() {
        // Verify live datasource listing
        List<Map<String, Object>> dsList = templates.listDataSources();
        assertThat(dsList).hasSize(2);
        assertThat(dsList.get(0).get("bound")).isEqualTo(true);
        assertThat(dsList.get(0).get("dataSourceName")).isEqualTo("analytics-db");

        // Configure multi-tenant columnQuery, eventQuery, eventByIdQuery & custom queryParams
        templates.update(templateId, new UpdateTemplateRequest(
                "Generic Events", "Testing SQL & Events", null,
                null, null, null,
                "SELECT region_code, channel FROM ext_events WHERE tenant_id = :tenantId LIMIT :limit",
                RuleManagerModule.COLUMN_DATA,
                "SELECT event_id, region_code, metric_val, channel FROM ext_events WHERE tenant_id = :tenantId LIMIT :limit",
                "SELECT event_id, region_code, metric_val, channel FROM ext_events WHERE tenant_id = :tenantId AND event_id = :recordId",
                Map.of("limit", "25")));

        // Discover columns scoped to tenant-north -> REGION_CODE samples should only contain EU/US (not APAC)
        Map<String, Object> sync = templates.refreshColumns(templateId,
                new RefreshColumnsRequest("tenant-north", null, RuleManagerModule.COLUMN_DATA));
        assertThat(sync.get("mode")).isEqualTo("data");
        assertThat(((Number) sync.get("added")).intValue()).isEqualTo(2);
        assertThat(sync.get("datasourceName")).isEqualTo("analytics-db");

        Map<String, Object> tpl = templates.get(templateId);
        List<Map<String, Object>> vars = (List<Map<String, Object>>) tpl.get("variables");
        Map<String, Object> region = vars.stream()
                .filter(v -> "REGION_CODE".equalsIgnoreCase(String.valueOf(v.get("techName")))).findFirst().orElseThrow();
        assertThat(region.get("visibility")).isEqualTo("HIDDEN");
        assertThat((List<String>) region.get("sampleValues")).containsExactlyInAnyOrder("EU", "US");

        // Also test metadata SQL (information_schema.columns)
        templates.update(templateId, new UpdateTemplateRequest(
                "Generic Events", "Testing SQL & Events", null,
                null, null, null,
                "SELECT column_name, data_type FROM information_schema.columns WHERE lower(table_name) = :table_name",
                RuleManagerModule.COLUMN_DATA,
                "SELECT event_id, region_code, metric_val, channel FROM ext_events WHERE tenant_id = :tenantId LIMIT :limit",
                "SELECT event_id, region_code, metric_val, channel FROM ext_events WHERE tenant_id = :tenantId AND event_id = :recordId",
                Map.of("table_name", "ext_events", "limit", "25")));
        Map<String, Object> metaSync = templates.refreshColumns(templateId, new RefreshColumnsRequest("tenant-north", null, null));
        assertThat(metaSync.get("mode")).isEqualTo("metadata");
        assertThat(((Number) metaSync.get("added")).intValue()).isGreaterThanOrEqualTo(1);

        // Single-record lookup via multi-tenant eventByIdQuery (:tenantId = tenant-north, :recordId = E-101)
        Map<String, Object> explained = simulation.explain(new ExplainRequest(ruleSetId, null, null, "E-101", null));
        assertThat((Map<String, String>) explained.get("outputs")).containsEntry("DECISION", "STOP");

        // Replay via multi-tenant eventQuery (:tenantId = tenant-north -> 2 rows, NOT tenant-south's row)
        Map<String, Object> replay = simulation.replay(new ReplayRequest(ruleSetId, null, null, null, 50));
        assertThat(replay.get("source")).isEqualTo("event_dataset");
        assertThat(replay.get("totalRecords")).isEqualTo(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void registeredSampleEventsUpsertExplainReplayAndTelemetryWorkEndToEnd() {
        // Register 1 event via API
        Map<String, Object> ev1 = simulation.upsertSampleEvent(ruleSetId, new SampleEventRequest(
                "TRX-9001", "High Value Event", "Escalated event for analyst testing",
                List.of("high-value", "smoke"),
                Map.of("metric_val", "1500", "region_code", "EU"),
                "DECISION", "STOP"));
        assertThat(ev1.get("upserted")).isEqualTo("CREATED");
        assertThat(ev1.get("externalId")).isEqualTo("TRX-9001");

        // Re-registering same externalId upserts instead of duplicating
        Map<String, Object> ev1Upd = simulation.upsertSampleEvent(ruleSetId, new SampleEventRequest(
                "TRX-9001", "High Value Event (Updated)", null,
                List.of("high-value"),
                Map.of("metric_val", "2000"),
                "DECISION", "STOP"));
        assertThat(ev1Upd.get("upserted")).isEqualTo("UPDATED");
        assertThat(simulation.listSampleEvents(ruleSetId, null)).hasSize(1);

        // Batch register additional event
        Map<String, Object> batch = simulation.upsertSampleEventsBatch(ruleSetId, List.of(
                new SampleEventRequest("TRX-9002", "Low Value Event", null, List.of("normal"),
                        Map.of("metric_val", "50"), null, null)));
        assertThat(batch.get("created")).isEqualTo(1);
        assertThat(simulation.listSampleEvents(ruleSetId, "Low")).hasSize(1);

        // Explain directly by registered externalId (no DB query needed!)
        Map<String, Object> exp = simulation.explain(new ExplainRequest(ruleSetId, null, null, "TRX-9001", null));
        assertThat(exp.get("source")).isEqualTo("registered_event");
        assertThat((Map<String, String>) exp.get("outputs")).containsEntry("DECISION", "STOP");

        // Replay explicitly against registered events
        Map<String, Object> rep = simulation.replay(new ReplayRequest(
                ruleSetId, null, null, null, 100, true, null));
        assertThat(rep.get("source")).isEqualTo("registered_events");
        assertThat(rep.get("totalRecords")).isEqualTo(2);

        // Telemetry explicitly against registered events
        Map<String, Object> tel = simulation.telemetry(new TelemetryRequest(
                ruleSetId, null, null, 100, null, true));
        assertThat(tel.get("source")).isEqualTo("registered_events");
        assertThat(tel.get("eventsEvaluated")).isEqualTo(2);
    }
}
