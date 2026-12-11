package ai.octryx.capisco.modules.rulemanager.service;

import ai.octryx.capisco.moduleapi.ModuleDataSources;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalCodec;
import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalRule;
import ai.octryx.capisco.modules.rulemanager.module.RuleManagerExceptionHandler.ValidationException;
import ai.octryx.capisco.modules.rulemanager.module.RuleManagerExceptionHandler.ValidationException.Violation;
import ai.octryx.capisco.modules.rulemanager.module.RuleManagerModule;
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
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Manages reusable rule-set templates, two-layer variable curation (Expert -> Business Analyst),
 * Field Packs, and per-tenant variable entitlements.
 *
 * <p>A single template can catalog thousands of raw technical fields (defaulting to
 * {@code HIDDEN} when discovered from a dataset) while exposing only a curated subset of
 * {@code GLOBAL} and tenant-entitled {@code RESTRICTED} business fields to each tenant's
 * rule authors.
 */
@Service
public class TemplateService {

    private static final Pattern TECH_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_.]{0,127}");
    private static final Set<String> IO_TYPES = Set.of("INPUT", "OUTPUT", "SCORE");
    private static final Set<String> VALUE_TYPES = Set.of("TEXT", "NUMBER", "LIST", "OPTION", "SCORE");
    private static final Set<String> VISIBILITIES = Set.of("HIDDEN", "GLOBAL", "RESTRICTED");
    private static final Set<String> OUTPUT_ROLES = Set.of("DECISION", "OUTPUT", "HINT");

    private final RuleManagerSchema schema;
    private final ValueListService valueLists;
    private final TenantAccess tenants;
    private ModuleDataSources dataSources;

    public TemplateService(RuleManagerSchema schema, ValueListService valueLists, TenantAccess tenants) {
        this.schema = schema;
        this.valueLists = valueLists;
        this.tenants = tenants;
    }

    @Autowired(required = false)
    public void setDataSources(ModuleDataSources dataSources) {
        this.dataSources = dataSources;
    }

    public record OptionInput(String techValue, String label, String color, String meaning) {
        public OptionInput(String techValue, String label, String color) {
            this(techValue, label, color, null);
        }
    }

    public record VariableInput(
            String techName,
            String name,
            String description,
            String category,
            String unit,
            String ioType,
            String valueType,
            Long listId,
            Boolean required,
            Integer scoreMin,
            Integer scoreMax,
            List<OptionInput> options,
            String visibility,
            List<String> allowedOperators,
            List<String> sampleValues,
            List<String> entitledTenants,
            String outputRole) {

        /** Convenience constructor for 12-arg callers. */
        public VariableInput(String techName, String name, String description, String category, String unit,
                             String ioType, String valueType, Long listId, Boolean required,
                             Integer scoreMin, Integer scoreMax, List<OptionInput> options) {
            this(techName, name, description, category, unit, ioType, valueType, listId, required,
                    scoreMin, scoreMax, options, null, null, null, null, null);
        }

        /** Convenience constructor for 16-arg callers. */
        public VariableInput(String techName, String name, String description, String category, String unit,
                             String ioType, String valueType, Long listId, Boolean required,
                             Integer scoreMin, Integer scoreMax, List<OptionInput> options,
                             String visibility, List<String> allowedOperators,
                             List<String> sampleValues, List<String> entitledTenants) {
            this(techName, name, description, category, unit, ioType, valueType, listId, required,
                    scoreMin, scoreMax, options, visibility, allowedOperators, sampleValues, entitledTenants, null);
        }
    }

    public record CreateTemplateRequest(
            String techName,
            String name,
            String purpose,
            String description,
            String eventTable,
            String eventIdColumn,
            String eventTimeColumn,
            String columnQuery,
            List<VariableInput> variables,
            String datasourceKey,
            String eventQuery,
            String eventByIdQuery,
            Map<String, String> queryParams) {

        /** Convenience constructor for 9-arg callers. */
        public CreateTemplateRequest(String techName, String name, String purpose, String description,
                                     String eventTable, String eventIdColumn, String eventTimeColumn,
                                     String columnQuery, List<VariableInput> variables) {
            this(techName, name, purpose, description, eventTable, eventIdColumn, eventTimeColumn,
                    columnQuery, variables, null, null, null, null);
        }
    }

    public record UpdateTemplateRequest(
            String name,
            String purpose,
            String description,
            String eventTable,
            String eventIdColumn,
            String eventTimeColumn,
            String columnQuery,
            String datasourceKey,
            String eventQuery,
            String eventByIdQuery,
            Map<String, String> queryParams) {

        /** Convenience constructor for 7-arg callers. */
        public UpdateTemplateRequest(String name, String purpose, String description,
                                     String eventTable, String eventIdColumn, String eventTimeColumn,
                                     String columnQuery) {
            this(name, purpose, description, eventTable, eventIdColumn, eventTimeColumn,
                    columnQuery, null, null, null, null);
        }
    }

    public record RefreshColumnsRequest(
            String tenantId,
            Map<String, String> params,
            String datasourceKey) {}

    public record BulkCurateRequest(
            List<Long> variableIds,
            String visibility,
            String category,
            Boolean deprecated,
            Boolean active,
            List<String> allowedOperators,
            List<String> addTenants,
            List<String> removeTenants,
            Long addToPackId,
            Long removeFromPackId) {}

    public record CreateFieldPackRequest(
            String name,
            String description,
            List<Long> variableIds,
            List<String> tenantIds) {}

    public List<Map<String, Object>> list(boolean includeRetired) {
        String sql = """
                SELECT t.*,
                       (SELECT count(*) FROM rm_variable v WHERE v.template_id = t.id AND v.active = true) AS variable_count,
                       (SELECT count(*) FROM rm_variable v WHERE v.template_id = t.id AND v.active = true AND v.visibility <> 'HIDDEN') AS curated_count,
                       (SELECT count(*) FROM rm_variable v WHERE v.template_id = t.id AND v.active = true AND v.visibility = 'HIDDEN') AS hidden_count,
                       (SELECT count(*) FROM rm_field_pack fp WHERE fp.template_id = t.id) AS pack_count,
                       (SELECT count(*) FROM rm_rule_set rs WHERE rs.template_id = t.id AND rs.retired_at IS NULL) AS rule_set_count
                  FROM rm_template t
                """ + (includeRetired ? "" : " WHERE t.retired_at IS NULL") + " ORDER BY lower(t.name), t.id";

        List<Map<String, Object>> rows = schema.jdbc().queryForList(sql, new MapSqlParameterSource());
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            out.add(toTemplateSummary(r));
        }
        return out;
    }

    public Map<String, Object> get(long templateId) {
        Map<String, Object> row = loadRow(templateId);
        List<Map<String, Object>> vars = variablesOf(templateId, true);
        Map<String, Object> out = toTemplateSummary(row);
        out.put("variables", vars);
        out.put("fieldPacks", listFieldPacks(templateId));
        out.put("decisionVariable", resolveDecisionFromVariables(vars));
        out.put("outputChecks", computeOutputChecks(vars));
        return out;
    }

    /** Resolves the single DECISION output for a template (or proposes the sole OPTION output for migration). */
    public Map<String, Object> resolveDecisionVariable(long templateId) {
        return resolveDecisionFromVariables(variablesOf(templateId, false));
    }

    public List<Map<String, Object>> outputChecks(long templateId) {
        loadRow(templateId);
        return computeOutputChecks(variablesOf(templateId, true));
    }

    @Transactional
    public Map<String, Object> setOutputRole(long templateId, String techName, String rawRole) {
        loadRow(templateId);
        String role = normalizeOutputRole(rawRole);
        List<Map<String, Object>> rows = schema.jdbc().queryForList(
                "SELECT id, io_type FROM rm_variable WHERE template_id = :tid AND upper(tech_name) = upper(:tech)",
                new MapSqlParameterSource("tid", templateId).addValue("tech", techName));
        if (rows.isEmpty()) {
            throw new NoSuchElementException("Variable '" + techName + "' not found in template " + templateId + ".");
        }
        long varId = ((Number) rows.get(0).get("id")).longValue();
        if (!"OUTPUT".equals(rows.get(0).get("io_type"))) {
            throw new ValidationException(List.of(new Violation("outputRole",
                    "Output role can only be set on variables with ioType OUTPUT.")));
        }
        if ("DECISION".equals(role)) {
            enforceSingleDecision(templateId, varId);
        }
        schema.jdbc().update("UPDATE rm_variable SET output_role = :role WHERE id = :id",
                new MapSqlParameterSource("role", role).addValue("id", varId));
        return get(templateId);
    }

    @Transactional
    public Map<String, Object> updateOutputOptions(long templateId, String techName, List<OptionInput> options) {
        loadRow(templateId);
        List<Map<String, Object>> rows = schema.jdbc().queryForList(
                "SELECT id, io_type, value_type, list_id, name FROM rm_variable WHERE template_id = :tid AND upper(tech_name) = upper(:tech)",
                new MapSqlParameterSource("tid", templateId).addValue("tech", techName));
        if (rows.isEmpty()) {
            throw new NoSuchElementException("Variable '" + techName + "' not found in template " + templateId + ".");
        }
        Map<String, Object> row = rows.get(0);
        if (!"OUTPUT".equals(row.get("io_type")) || !"OPTION".equals(row.get("value_type"))) {
            throw new ValidationException(List.of(new Violation("options",
                    "Options and meanings apply only to OUTPUT variables of type OPTION.")));
        }
        if (options == null || options.isEmpty()) {
            throw new ValidationException(List.of(new Violation("options",
                    "At least one option is required.")));
        }
        List<ValueListService.EntryInput> entries = new ArrayList<>(options.size());
        for (OptionInput o : options) {
            if (o == null || o.techValue() == null || o.techValue().isBlank()) {
                throw new ValidationException(List.of(new Violation("options",
                        "Every option requires a non-empty value.")));
            }
            entries.add(new ValueListService.EntryInput(
                    o.techValue().trim(),
                    o.label() == null || o.label().isBlank() ? o.techValue().trim() : o.label().trim(),
                    null, o.color(), o.meaning()));
        }
        Long listId = row.get("list_id") instanceof Number n ? n.longValue() : null;
        if (listId == null) {
            long createdId = valueLists.createOptionList(techName, null, entries);
            schema.jdbc().update("UPDATE rm_variable SET list_id = :lid WHERE id = :id",
                    new MapSqlParameterSource("lid", createdId).addValue("id", row.get("id")));
        } else {
            valueLists.replaceOptionEntries(listId, entries);
        }
        return get(templateId);
    }

    /** Returns all variables of a template with their direct tenant entitlements and pack memberships (Expert view). */
    public List<Map<String, Object>> variablesOf(long templateId, boolean includeInactive) {
        String sql = """
                SELECT v.id, v.uuid, v.tech_name, v.name, v.description, v.category, v.unit,
                       v.io_type, v.value_type, v.list_id, v.required, v.active,
                       v.visibility, v.deprecated, v.allowed_operators, v.sample_values, v.output_role,
                       v.score_min, v.score_max, v.rank,
                       l.name AS list_name, l.match_mode AS list_match_mode
                  FROM rm_variable v
                  LEFT JOIN rm_value_list l ON l.id = v.list_id
                 WHERE v.template_id = :tid
                """ + (includeInactive ? "" : " AND v.active = true") + " ORDER BY v.io_type, v.rank, lower(v.name)";

        List<Map<String, Object>> rows = schema.jdbc().queryForList(sql, new MapSqlParameterSource("tid", templateId));
        Map<Long, List<String>> directTenantsByVar = loadDirectEntitlements(templateId);
        Map<Long, List<Long>> packsByVar = loadPackMemberships(templateId);

        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            out.add(toVariableDto(r, directTenantsByVar, packsByVar, null));
        }
        return out;
    }

    /**
     * Returns the curated variables effectively visible to a specific tenant (Business Analyst view):
     * all active {@code GLOBAL} variables plus {@code RESTRICTED} variables granted directly or via
     * an assigned Field Pack.
     */
    public List<Map<String, Object>> variablesForTenant(long templateId, String tenantId) {
        loadRow(templateId);
        var params = new MapSqlParameterSource("tid", templateId)
                .addValue("tenantId", tenantId == null ? "" : tenantId.trim());

        List<Map<String, Object>> rows = schema.jdbc().queryForList("""
                SELECT v.id, v.uuid, v.tech_name, v.name, v.description, v.category, v.unit,
                       v.io_type, v.value_type, v.list_id, v.required, v.active,
                       v.visibility, v.deprecated, v.allowed_operators, v.sample_values, v.output_role,
                       v.score_min, v.score_max, v.rank,
                       l.name AS list_name, l.match_mode AS list_match_mode
                  FROM rm_variable v
                  LEFT JOIN rm_value_list l ON l.id = v.list_id
                 WHERE v.template_id = :tid
                   AND v.active = true
                   AND (
                        v.visibility = 'GLOBAL'
                        OR (v.visibility = 'RESTRICTED' AND (
                            EXISTS (
                                SELECT 1 FROM rm_variable_entitlement ve
                                 WHERE ve.variable_id = v.id AND ve.tenant_id = :tenantId
                            )
                            OR EXISTS (
                                SELECT 1 FROM rm_field_pack_variable fpv
                                  JOIN rm_tenant_field_pack tfp ON tfp.pack_id = fpv.pack_id
                                 WHERE fpv.variable_id = v.id AND tfp.tenant_id = :tenantId
                            )
                        ))
                   )
                 ORDER BY v.io_type, v.rank, lower(v.name)
                """, params);

        // Identify grant source per variable for helpful UI badges
        Map<Long, List<String>> packNamesByVar = loadTenantGrantingPacks(templateId, tenantId == null ? "" : tenantId.trim());
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            long vid = ((Number) r.get("id")).longValue();
            String vis = String.valueOf(r.get("visibility"));
            String grantSource = "GLOBAL".equals(vis) ? "GLOBAL"
                    : !packNamesByVar.getOrDefault(vid, List.of()).isEmpty()
                        ? "PACK:" + String.join(", ", packNamesByVar.get(vid))
                        : "TENANT";
            out.add(toVariableDto(r, Map.of(), Map.of(), grantSource));
        }
        return out;
    }

    /** Expert preview: summary + exact curated variable list a given tenant will see. */
    public Map<String, Object> previewForTenant(long templateId, String tenantId) {
        Map<String, Object> tpl = loadRow(templateId);
        List<Map<String, Object>> visible = variablesForTenant(templateId, tenantId);
        Map<String, Integer> byCategory = new LinkedHashMap<>();
        int globalCount = 0;
        int tenantSpecificCount = 0;
        for (Map<String, Object> v : visible) {
            String cat = v.get("category") != null ? String.valueOf(v.get("category")) : "General";
            byCategory.merge(cat, 1, Integer::sum);
            if ("GLOBAL".equals(v.get("visibility"))) globalCount++;
            else tenantSpecificCount++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("templateId", templateId);
        out.put("tenantId", tenantId);
        out.put("tenantName", tenants.displayName(tenantId));
        out.put("totalCatalogVariables", tpl.get("variable_count") instanceof Number n ? n.intValue() : 0);
        out.put("visibleCount", visible.size());
        out.put("globalCount", globalCount);
        out.put("tenantSpecificCount", tenantSpecificCount);
        out.put("byCategory", byCategory);
        out.put("variables", visible);
        return out;
    }

    /** Effective allowed uppercase variable names for validation of a tenant's rule set. */
    public Set<String> allowedVariableNamesForTenant(long templateId, String tenantId) {
        List<Map<String, Object>> vars = variablesForTenant(templateId, tenantId);
        Set<String> out = new LinkedHashSet<>(vars.size());
        for (Map<String, Object> v : vars) {
            out.add(String.valueOf(v.get("techName")).toUpperCase(Locale.ROOT));
        }
        return out;
    }

    @Transactional
    public Map<String, Object> create(CreateTemplateRequest req) {
        if (req == null || req.name() == null || req.name().isBlank()) {
            throw new IllegalArgumentException("Template name is required.");
        }
        String name = req.name().trim();
        String techName = req.techName() != null && !req.techName().isBlank()
                ? req.techName().trim() : slugTechName(name);
        if (!TECH_NAME.matcher(techName).matches()) {
            throw new IllegalArgumentException("Template technical name must start with a letter and use letters, digits, _ or .");
        }

        var jdbc = schema.jdbc();
        Integer exists = jdbc.queryForObject(
                "SELECT count(*) FROM rm_template WHERE lower(tech_name) = lower(:t)",
                new MapSqlParameterSource("t", techName), Integer.class);
        if (exists != null && exists > 0) {
            throw new IllegalStateException("A template with technical name '" + techName + "' already exists.");
        }

        Timestamp now = Timestamp.from(Instant.now());
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update("""
                INSERT INTO rm_template
                    (uuid, tech_name, name, purpose, description, event_table, event_id_column, event_time_column,
                     column_query, datasource_key, event_query, event_by_id_query, query_params_json,
                     created_by, created_at, updated_at)
                VALUES
                    (:uuid, :techName, :name, :purpose, :description, :eventTable, :eventIdCol, :eventTimeCol,
                     :columnQuery, :datasourceKey, :eventQuery, :eventByIdQuery, :queryParamsJson,
                     :user, :now, :now)
                """,
                new MapSqlParameterSource()
                        .addValue("uuid", UUID.randomUUID().toString())
                        .addValue("techName", techName)
                        .addValue("name", name)
                        .addValue("purpose", trimOrNull(req.purpose()))
                        .addValue("description", trimOrNull(req.description()))
                        .addValue("eventTable", trimOrNull(req.eventTable()))
                        .addValue("eventIdCol", trimOrNull(req.eventIdColumn()))
                        .addValue("eventTimeCol", trimOrNull(req.eventTimeColumn()))
                        .addValue("columnQuery", trimOrNull(req.columnQuery()))
                        .addValue("datasourceKey", trimOrNull(req.datasourceKey()))
                        .addValue("eventQuery", trimOrNull(req.eventQuery()))
                        .addValue("eventByIdQuery", trimOrNull(req.eventByIdQuery()))
                        .addValue("queryParamsJson", serializeQueryParams(req.queryParams()))
                        .addValue("user", tenants.currentUser())
                        .addValue("now", now),
                kh, new String[]{"id"});

        long templateId = requireKey(kh);
        if (req.variables() != null) {
            int rank = 0;
            for (VariableInput v : req.variables()) {
                insertVariable(templateId, techName, v, rank++);
            }
        }
        return get(templateId);
    }

    @Transactional
    public Map<String, Object> update(long templateId, UpdateTemplateRequest req) {
        Map<String, Object> existing = loadRow(templateId);
        if (req == null || req.name() == null || req.name().isBlank()) {
            throw new IllegalArgumentException("Template name is required.");
        }
        String dsKey = req.datasourceKey() != null ? trimOrNull(req.datasourceKey()) : (String) existing.get("datasource_key");
        String eventQ = req.eventQuery() != null ? trimOrNull(req.eventQuery()) : (String) existing.get("event_query");
        String eventByIdQ = req.eventByIdQuery() != null ? trimOrNull(req.eventByIdQuery()) : (String) existing.get("event_by_id_query");
        String paramsJson = req.queryParams() != null ? serializeQueryParams(req.queryParams()) : (String) existing.get("query_params_json");

        schema.jdbc().update("""
                UPDATE rm_template
                   SET name = :name, purpose = :purpose, description = :description,
                       event_table = :eventTable, event_id_column = :eventIdCol,
                       event_time_column = :eventTimeCol, column_query = :columnQuery,
                       datasource_key = :datasourceKey, event_query = :eventQuery,
                       event_by_id_query = :eventByIdQuery, query_params_json = :queryParamsJson,
                       updated_at = :now
                 WHERE id = :id
                """,
                new MapSqlParameterSource()
                        .addValue("id", templateId)
                        .addValue("name", req.name().trim())
                        .addValue("purpose", trimOrNull(req.purpose()))
                        .addValue("description", trimOrNull(req.description()))
                        .addValue("eventTable", trimOrNull(req.eventTable()))
                        .addValue("eventIdCol", trimOrNull(req.eventIdColumn()))
                        .addValue("eventTimeCol", trimOrNull(req.eventTimeColumn()))
                        .addValue("columnQuery", trimOrNull(req.columnQuery()))
                        .addValue("datasourceKey", dsKey)
                        .addValue("eventQuery", eventQ)
                        .addValue("eventByIdQuery", eventByIdQ)
                        .addValue("queryParamsJson", paramsJson)
                        .addValue("now", Timestamp.from(Instant.now())));
        return get(templateId);
    }

    @Transactional
    public Map<String, Object> addVariable(long templateId, VariableInput v) {
        Map<String, Object> tpl = loadRow(templateId);
        Integer nextRank = schema.jdbc().queryForObject(
                "SELECT COALESCE(max(rank), -1) + 1 FROM rm_variable WHERE template_id = :tid",
                new MapSqlParameterSource("tid", templateId), Integer.class);
        insertVariable(templateId, (String) tpl.get("tech_name"), v, nextRank == null ? 0 : nextRank);
        return get(templateId);
    }

    /**
     * Updates an existing template variable's metadata, direction (INPUT/OUTPUT/SCORE),
     * valueType (TEXT/NUMBER/OPTION/LIST/SCORE), visibility, and options.
     */
    @Transactional
    public Map<String, Object> updateVariable(long templateId, String techName, VariableInput v) {
        Map<String, Object> tpl = loadRow(templateId);
        List<Map<String, Object>> rows = schema.jdbc().queryForList(
                "SELECT * FROM rm_variable WHERE template_id = :tid AND upper(tech_name) = upper(:tech)",
                new MapSqlParameterSource("tid", templateId).addValue("tech", techName));
        if (rows.isEmpty()) {
            throw new NoSuchElementException("Variable '" + techName + "' not found in template " + templateId + ".");
        }
        Map<String, Object> cur = rows.get(0);
        long varId = ((Number) cur.get("id")).longValue();

        String name = (v != null && v.name() != null && !v.name().isBlank()) ? v.name().trim() : (String) cur.get("name");
        String description = (v != null && v.description() != null) ? trimOrNull(v.description()) : (String) cur.get("description");
        String category = (v != null && v.category() != null) ? trimOrNull(v.category()) : (String) cur.get("category");
        String unit = (v != null && v.unit() != null) ? trimOrNull(v.unit()) : (String) cur.get("unit");
        String ioType = (v != null && v.ioType() != null && !v.ioType().isBlank())
                ? v.ioType().trim().toUpperCase(Locale.ROOT) : (String) cur.get("io_type");
        String valueType = (v != null && v.valueType() != null && !v.valueType().isBlank())
                ? v.valueType().trim().toUpperCase(Locale.ROOT) : (String) cur.get("value_type");
        String visibility = (v != null && v.visibility() != null && !v.visibility().isBlank())
                ? normalizeVisibility(v.visibility()) : (String) cur.get("visibility");
        String outputRole = (v != null && v.outputRole() != null)
                ? normalizeOutputRole(v.outputRole()) : (String) cur.get("output_role");
        boolean required = (v != null && v.required() != null) ? v.required() : Boolean.TRUE.equals(cur.get("required"));

        if (!IO_TYPES.contains(ioType)) {
            throw new IllegalArgumentException("Unsupported ioType '" + ioType + "'. Use INPUT, OUTPUT, or SCORE.");
        }
        if (!VALUE_TYPES.contains(valueType)) {
            throw new IllegalArgumentException("Unsupported valueType '" + valueType + "'. Use TEXT, NUMBER, LIST, OPTION, or SCORE.");
        }
        if (!"OUTPUT".equals(ioType)) {
            outputRole = null;
        } else if ("DECISION".equals(outputRole)) {
            enforceSingleDecision(templateId, varId);
        }

        Long listId = cur.get("list_id") instanceof Number n ? n.longValue() : null;
        if (v != null && v.listId() != null) {
            listId = v.listId();
        }
        if (("OPTION".equals(valueType) || "LIST".equals(valueType)) && v != null && v.options() != null && !v.options().isEmpty()) {
            List<ValueListService.EntryInput> entries = v.options().stream()
                    .filter(o -> o != null && o.techValue() != null && !o.techValue().isBlank())
                    .map(o -> new ValueListService.EntryInput(
                            o.techValue().trim(),
                            o.label() == null || o.label().isBlank() ? o.techValue().trim() : o.label().trim(),
                            null, o.color(), o.meaning()))
                    .toList();
            if (!entries.isEmpty()) {
                if (listId == null) {
                    listId = valueLists.createOptionList(tpl.get("tech_name") + "." + cur.get("tech_name"), description, entries);
                } else {
                    valueLists.replaceOptionEntries(listId, entries);
                }
            }
        } else if ("OPTION".equals(valueType) && listId == null) {
            throw new IllegalArgumentException("OPTION variable '" + techName + "' requires at least one option (CODE=Label) or a listId.");
        }

        String samplesJson = (v != null && v.sampleValues() != null)
                ? (v.sampleValues().isEmpty() ? null : CanonicalCodec.toJson(v.sampleValues()))
                : (String) cur.get("sample_values");

        schema.jdbc().update("""
                UPDATE rm_variable
                   SET name = :name,
                       description = :desc,
                       category = :cat,
                       unit = :unit,
                       io_type = :ioType,
                       value_type = :valType,
                       list_id = :listId,
                       required = :req,
                       visibility = :vis,
                       output_role = :outputRole,
                       sample_values = :samples
                 WHERE id = :id
                """,
                new MapSqlParameterSource()
                        .addValue("id", varId)
                        .addValue("name", name)
                        .addValue("desc", description)
                        .addValue("cat", category)
                        .addValue("unit", unit)
                        .addValue("ioType", ioType)
                        .addValue("valType", valueType)
                        .addValue("listId", listId)
                        .addValue("req", required)
                        .addValue("vis", visibility)
                        .addValue("outputRole", outputRole)
                        .addValue("samples", samplesJson));

        return get(templateId);
    }

    /**
     * Batch-imports parsed schema columns (from SQL DDL, CSV header, JSON sample, or CI pipelines)
     * as HIDDEN by default (existing columns are preserved untouched and counted as skipped).
     */
    @Transactional
    public Map<String, Object> importVariables(long templateId, List<VariableInput> incoming) {
        Map<String, Object> tpl = loadRow(templateId);
        if (incoming == null || incoming.isEmpty()) {
            throw new IllegalArgumentException("At least one column/variable is required to import.");
        }
        List<String> existing = schema.jdbc().queryForList(
                "SELECT upper(tech_name) FROM rm_variable WHERE template_id = :tid",
                new MapSqlParameterSource("tid", templateId), String.class);
        Set<String> seen = new LinkedHashSet<>(existing);
        Integer nextRank = schema.jdbc().queryForObject(
                "SELECT COALESCE(max(rank), -1) + 1 FROM rm_variable WHERE template_id = :tid",
                new MapSqlParameterSource("tid", templateId), Integer.class);
        int rank = nextRank == null ? 0 : nextRank;

        int added = 0;
        int skipped = 0;
        for (VariableInput raw : incoming) {
            if (raw == null || raw.techName() == null || raw.techName().isBlank()) {
                skipped++;
                continue;
            }
            String tech = raw.techName().trim();
            if (!TECH_NAME.matcher(tech).matches() || !seen.add(tech.toUpperCase(Locale.ROOT))) {
                skipped++;
                continue;
            }
            String vis = raw.visibility() == null || raw.visibility().isBlank() ? "HIDDEN" : raw.visibility();
            insertVariable(templateId, (String) tpl.get("tech_name"),
                    new VariableInput(
                            tech,
                            raw.name() == null || raw.name().isBlank() ? humanize(tech) : raw.name().trim(),
                            raw.description(),
                            raw.category() == null || raw.category().isBlank() ? "Uncurated" : raw.category().trim(),
                            raw.unit(),
                            raw.ioType() == null || raw.ioType().isBlank() ? "INPUT" : raw.ioType(),
                            raw.valueType() == null || raw.valueType().isBlank() ? "TEXT" : raw.valueType(),
                            raw.listId(), Boolean.TRUE.equals(raw.required()),
                            raw.scoreMin(), raw.scoreMax(), raw.options(),
                            vis, raw.allowedOperators(), raw.sampleValues(), raw.entitledTenants(), raw.outputRole()),
                    rank++);
            added++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("added", added);
        out.put("skipped", skipped);
        out.put("template", get(templateId));
        return out;
    }

    /**
     * Bulk curation endpoint for Experts managing hundreds or thousands of variables:
     * updates visibility, category, deprecated flag, allowed operators, direct tenant entitlements,
     * and Field Pack memberships in one atomic transaction.
     */
    @Transactional
    public Map<String, Object> bulkCurate(long templateId, BulkCurateRequest req) {
        loadRow(templateId);
        if (req == null || req.variableIds() == null || req.variableIds().isEmpty()) {
            throw new IllegalArgumentException("Select at least one variable for bulk curation.");
        }
        var jdbc = schema.jdbc();
        List<Long> validIds = jdbc.queryForList(
                "SELECT id FROM rm_variable WHERE template_id = :tid AND id IN (:ids)",
                new MapSqlParameterSource("tid", templateId).addValue("ids", req.variableIds()),
                Long.class);
        if (validIds.isEmpty()) {
            throw new NoSuchElementException("No matching variables found in template " + templateId + ".");
        }

        if (req.visibility() != null && !req.visibility().isBlank()) {
            String vis = normalizeVisibility(req.visibility());
            jdbc.update("UPDATE rm_variable SET visibility = :vis WHERE id IN (:ids)",
                    new MapSqlParameterSource("vis", vis).addValue("ids", validIds));
        }
        if (req.category() != null) {
            jdbc.update("UPDATE rm_variable SET category = :cat WHERE id IN (:ids)",
                    new MapSqlParameterSource("cat", trimOrNull(req.category())).addValue("ids", validIds));
        }
        if (req.deprecated() != null) {
            jdbc.update("UPDATE rm_variable SET deprecated = :dep WHERE id IN (:ids)",
                    new MapSqlParameterSource("dep", req.deprecated()).addValue("ids", validIds));
        }
        if (req.active() != null) {
            jdbc.update("UPDATE rm_variable SET active = :act WHERE id IN (:ids)",
                    new MapSqlParameterSource("act", req.active()).addValue("ids", validIds));
        }
        if (req.allowedOperators() != null) {
            String opsJson = req.allowedOperators().isEmpty() ? null : CanonicalCodec.toJson(req.allowedOperators());
            jdbc.update("UPDATE rm_variable SET allowed_operators = :ops WHERE id IN (:ids)",
                    new MapSqlParameterSource("ops", opsJson).addValue("ids", validIds));
        }
        if (req.addTenants() != null && !req.addTenants().isEmpty()) {
            for (Long vid : validIds) {
                for (String t : req.addTenants()) {
                    if (t == null || t.isBlank()) continue;
                    grantDirectEntitlement(vid, t.trim());
                }
            }
        }
        if (req.removeTenants() != null && !req.removeTenants().isEmpty()) {
            jdbc.update("""
                    DELETE FROM rm_variable_entitlement
                     WHERE variable_id IN (:ids) AND tenant_id IN (:tenants)
                    """, new MapSqlParameterSource("ids", validIds).addValue("tenants", req.removeTenants()));
        }
        if (req.addToPackId() != null) {
            verifyPackBelongsToTemplate(templateId, req.addToPackId());
            for (Long vid : validIds) {
                addVariableToPack(req.addToPackId(), vid);
            }
        }
        if (req.removeFromPackId() != null) {
            verifyPackBelongsToTemplate(templateId, req.removeFromPackId());
            jdbc.update("DELETE FROM rm_field_pack_variable WHERE pack_id = :pid AND variable_id IN (:ids)",
                    new MapSqlParameterSource("pid", req.removeFromPackId()).addValue("ids", validIds));
        }
        return Map.of("updatedCount", validIds.size(), "template", get(templateId));
    }

    @Transactional
    public Map<String, Object> setVariableTenants(long templateId, String techName, List<String> tenantIds) {
        long varId = findVariableId(templateId, techName);
        var jdbc = schema.jdbc();
        jdbc.update("DELETE FROM rm_variable_entitlement WHERE variable_id = :vid",
                new MapSqlParameterSource("vid", varId));
        if (tenantIds != null) {
            for (String tid : tenantIds) {
                if (tid != null && !tid.isBlank()) {
                    grantDirectEntitlement(varId, tid.trim());
                }
            }
        }
        return get(templateId);
    }

    /**
     * Impact check before hiding or revoking a variable: reports every active publication
     * and open draft in this template (optionally scoped to one tenant) that references it.
     */
    public Map<String, Object> variableUsage(long templateId, String techName, String tenantFilter) {
        loadRow(templateId);
        String target = techName == null ? "" : techName.trim().toUpperCase(Locale.ROOT);
        var params = new MapSqlParameterSource("tid", templateId);
        String tenantClause = "";
        if (tenantFilter != null && !tenantFilter.isBlank()) {
            tenantClause = " AND rs.tenant_id = :tenantFilter";
            params.addValue("tenantFilter", tenantFilter.trim());
        }

        List<Map<String, Object>> activeUsages = new ArrayList<>();
        List<Map<String, Object>> pubRows = schema.jdbc().queryForList("""
                SELECT rs.id AS rule_set_id, rs.name AS rule_set_name, rs.tenant_id,
                       p.id AS publication_id, p.version_number, p.document_json
                  FROM rm_rule_set rs
                  JOIN rm_publication p ON p.id = rs.active_publication_id
                 WHERE rs.template_id = :tid AND rs.retired_at IS NULL
                """ + tenantClause, params);
        for (Map<String, Object> r : pubRows) {
            var doc = CanonicalCodec.readDocument((String) r.get("document_json"));
            int matchingRules = 0;
            for (var entry : doc.rules()) {
                if (ruleUsesVariable(entry.rule(), target)) matchingRules++;
            }
            if (matchingRules > 0) {
                Map<String, Object> u = new LinkedHashMap<>();
                u.put("ruleSetId", ((Number) r.get("rule_set_id")).longValue());
                u.put("ruleSetName", r.get("rule_set_name"));
                u.put("tenantId", r.get("tenant_id"));
                u.put("versionNumber", r.get("version_number"));
                u.put("ruleCount", matchingRules);
                activeUsages.add(u);
            }
        }

        List<Map<String, Object>> draftUsages = new ArrayList<>();
        List<Map<String, Object>> draftRows = schema.jdbc().queryForList("""
                SELECT rs.id AS rule_set_id, rs.name AS rule_set_name, rs.tenant_id,
                       dr.name AS rule_name, dr.canonical_json
                  FROM rm_rule_set rs
                  JOIN rm_draft d ON d.rule_set_id = rs.id
                  JOIN rm_draft_rule dr ON dr.draft_id = d.id
                 WHERE rs.template_id = :tid AND rs.retired_at IS NULL
                """ + tenantClause, params);
        for (Map<String, Object> r : draftRows) {
            if (ruleUsesVariable(CanonicalCodec.readRule((String) r.get("canonical_json")), target)) {
                Map<String, Object> u = new LinkedHashMap<>();
                u.put("ruleSetId", ((Number) r.get("rule_set_id")).longValue());
                u.put("ruleSetName", r.get("rule_set_name"));
                u.put("tenantId", r.get("tenant_id"));
                u.put("ruleName", r.get("rule_name"));
                draftUsages.add(u);
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("techName", techName);
        out.put("inUse", !activeUsages.isEmpty() || !draftUsages.isEmpty());
        out.put("activePublications", activeUsages);
        out.put("draftRules", draftUsages);
        return out;
    }

    // ------------------------------------------------------------- Field Packs

    public List<Map<String, Object>> listFieldPacks(long templateId) {
        var jdbc = schema.jdbc();
        List<Map<String, Object>> packs = jdbc.queryForList("""
                SELECT id, uuid, name, description, created_by, created_at
                  FROM rm_field_pack
                 WHERE template_id = :tid
                 ORDER BY lower(name), id
                """, new MapSqlParameterSource("tid", templateId));

        List<Map<String, Object>> out = new ArrayList<>(packs.size());
        for (Map<String, Object> p : packs) {
            long pid = ((Number) p.get("id")).longValue();
            List<Long> varIds = jdbc.queryForList(
                    "SELECT variable_id FROM rm_field_pack_variable WHERE pack_id = :pid ORDER BY variable_id",
                    new MapSqlParameterSource("pid", pid), Long.class);
            List<String> tenantIds = jdbc.queryForList(
                    "SELECT tenant_id FROM rm_tenant_field_pack WHERE pack_id = :pid ORDER BY tenant_id",
                    new MapSqlParameterSource("pid", pid), String.class);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", pid);
            item.put("uuid", p.get("uuid"));
            item.put("name", p.get("name"));
            item.put("description", p.get("description"));
            item.put("variableIds", varIds);
            item.put("tenantIds", tenantIds);
            item.put("variableCount", varIds.size());
            item.put("tenantCount", tenantIds.size());
            out.add(item);
        }
        return out;
    }

    @Transactional
    public Map<String, Object> createFieldPack(long templateId, CreateFieldPackRequest req) {
        loadRow(templateId);
        if (req == null || req.name() == null || req.name().isBlank()) {
            throw new IllegalArgumentException("Field pack name is required.");
        }
        String name = req.name().trim();
        KeyHolder kh = new GeneratedKeyHolder();
        schema.jdbc().update("""
                INSERT INTO rm_field_pack (uuid, template_id, name, description, created_by, created_at)
                VALUES (:uuid, :tid, :name, :desc, :user, :now)
                """,
                new MapSqlParameterSource()
                        .addValue("uuid", UUID.randomUUID().toString())
                        .addValue("tid", templateId)
                        .addValue("name", name)
                        .addValue("desc", trimOrNull(req.description()))
                        .addValue("user", tenants.currentUser())
                        .addValue("now", Timestamp.from(Instant.now())),
                kh, new String[]{"id"});
        long packId = requireKey(kh);
        if (req.variableIds() != null && !req.variableIds().isEmpty()) {
            setFieldPackVariables(templateId, packId, req.variableIds());
        }
        if (req.tenantIds() != null && !req.tenantIds().isEmpty()) {
            setFieldPackTenants(templateId, packId, req.tenantIds());
        }
        return listFieldPacks(templateId).stream()
                .filter(p -> ((Number) p.get("id")).longValue() == packId)
                .findFirst().orElseThrow();
    }

    @Transactional
    public List<Map<String, Object>> setFieldPackVariables(long templateId, long packId, List<Long> variableIds) {
        verifyPackBelongsToTemplate(templateId, packId);
        var jdbc = schema.jdbc();
        jdbc.update("DELETE FROM rm_field_pack_variable WHERE pack_id = :pid",
                new MapSqlParameterSource("pid", packId));
        if (variableIds != null && !variableIds.isEmpty()) {
            List<Long> valid = jdbc.queryForList(
                    "SELECT id FROM rm_variable WHERE template_id = :tid AND id IN (:ids)",
                    new MapSqlParameterSource("tid", templateId).addValue("ids", variableIds), Long.class);
            for (Long vid : valid) {
                addVariableToPack(packId, vid);
            }
        }
        return listFieldPacks(templateId);
    }

    @Transactional
    public List<Map<String, Object>> setFieldPackTenants(long templateId, long packId, List<String> tenantIds) {
        verifyPackBelongsToTemplate(templateId, packId);
        var jdbc = schema.jdbc();
        jdbc.update("DELETE FROM rm_tenant_field_pack WHERE pack_id = :pid",
                new MapSqlParameterSource("pid", packId));
        if (tenantIds != null) {
            Set<String> unique = new LinkedHashSet<>();
            for (String tid : tenantIds) {
                if (tid != null && !tid.isBlank() && unique.add(tid.trim())) {
                    jdbc.update("INSERT INTO rm_tenant_field_pack (pack_id, tenant_id) VALUES (:pid, :tid)",
                            new MapSqlParameterSource("pid", packId).addValue("tid", tid.trim()));
                }
            }
        }
        return listFieldPacks(templateId);
    }

    @Transactional
    public void deleteFieldPack(long templateId, long packId) {
        verifyPackBelongsToTemplate(templateId, packId);
        schema.jdbc().update("DELETE FROM rm_field_pack WHERE id = :pid",
                new MapSqlParameterSource("pid", packId));
    }

    @Transactional
    public Map<String, Object> setVariableActive(long templateId, String techName, boolean active) {
        loadRow(templateId);
        int updated = schema.jdbc().update("""
                UPDATE rm_variable SET active = :active
                 WHERE template_id = :tid AND upper(tech_name) = upper(:tech)
                """,
                new MapSqlParameterSource()
                        .addValue("tid", templateId)
                        .addValue("tech", techName)
                        .addValue("active", active));
        if (updated == 0) {
            throw new NoSuchElementException("Variable '" + techName + "' not found in template " + templateId + ".");
        }
        return get(templateId);
    }

    @Transactional
    public void deleteVariable(long templateId, String techName) {
        loadRow(templateId);
        int deleted = schema.jdbc().update("""
                DELETE FROM rm_variable
                 WHERE template_id = :tid AND upper(tech_name) = upper(:tech)
                """,
                new MapSqlParameterSource().addValue("tid", templateId).addValue("tech", techName));
        if (deleted == 0) {
            throw new NoSuchElementException("Variable '" + techName + "' not found in template " + templateId + ".");
        }
    }

    /**
     * Reports the module's declared Capisco data source needs and their live binding state
     * so template editors can see which data sources are connected and select between them.
     */
    public List<Map<String, Object>> listDataSources() {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(describeNeed(RuleManagerModule.COLUMN_DATA, "Column & Schema Discovery"));
        out.add(describeNeed(RuleManagerModule.EVENT_DATA, "Events & Traffic Replay"));
        return out;
    }

    private Map<String, Object> describeNeed(String needKey, String roleLabel) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("needKey", needKey);
        item.put("role", roleLabel);
        if (dataSources == null) {
            item.put("bound", false);
            item.put("dataSourceName", null);
            item.put("schema", null);
            return item;
        }
        var opt = dataSources.find(needKey);
        if (opt.isPresent()) {
            var b = opt.get();
            item.put("bound", true);
            item.put("dataSourceName", b.getDataSourceName());
            item.put("schema", b.getSchema());
        } else {
            item.put("bound", false);
            item.put("dataSourceName", null);
            item.put("schema", null);
        }
        return item;
    }

    /**
     * Introspects columns from the template's configured {@code columnQuery} against Capisco's
     * bound data source with safe named parameters ({@code :tenantId}, {@code :tenantKey}, {@code :limit},
     * plus custom template {@code queryParams}). Supports BOTH:
     * <ul>
     *   <li><strong>Metadata / catalogue SQL</strong> (rows containing {@code column_name}, {@code tech_name}, or {@code field_name},
     *       e.g. {@code SELECT column_name, data_type FROM information_schema.columns WHERE ...}):
     *       each row becomes a field with mapped type, optional business label, category, and description.</li>
     *   <li><strong>Data sample SQL</strong> (e.g. {@code SELECT * FROM events WHERE tenant_id = :tenantId LIMIT :limit}):
     *       each result column becomes a field with inferred type and up to 5 sample values.</li>
     * </ul>
     * Newly discovered columns are imported safely as {@code HIDDEN} (uncurated); existing columns are preserved.
     */
    @Transactional
    public Map<String, Object> refreshColumns(long templateId) {
        return refreshColumns(templateId, null);
    }

    @Transactional
    public Map<String, Object> refreshColumns(long templateId, RefreshColumnsRequest req) {
        Map<String, Object> tpl = loadRow(templateId);
        String query = (String) tpl.get("column_query");
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Configure a columnQuery on this template before discovering columns.");
        }
        if (dataSources == null) {
            throw new IllegalStateException("Column data source service is not available.");
        }

        String requestedKey = req != null && req.datasourceKey() != null && !req.datasourceKey().isBlank()
                ? req.datasourceKey().trim()
                : (String) tpl.get("datasource_key");
        String targetNeed = RuleManagerModule.EVENT_DATA.equals(requestedKey)
                ? RuleManagerModule.EVENT_DATA
                : RuleManagerModule.COLUMN_DATA;

        var binding = dataSources.find(targetNeed)
                .or(() -> dataSources.find(RuleManagerModule.COLUMN_DATA.equals(targetNeed)
                        ? RuleManagerModule.EVENT_DATA : RuleManagerModule.COLUMN_DATA))
                .orElseGet(() -> dataSources.require(targetNeed));

        Map<String, Object> boundParams = buildSqlParameters(
                (String) tpl.get("query_params_json"),
                req == null ? null : req.params(),
                req == null ? null : req.tenantId(),
                null,
                50);

        List<Map<String, Object>> sampleRows;
        if (isMetadataCatalogQuery(query)) {
            sampleRows = binding.unfiltered(
                    "Template column catalogue discovery reads database schema metadata (column names and SQL types), not tenant business rows.")
                    .rows(query, boundParams);
        } else {
            sampleRows = binding.tenantScoped().rows(query, boundParams);
        }
        if (sampleRows.isEmpty()) {
            return Map.of(
                    "added", 0,
                    "columns", List.of(),
                    "mode", "empty",
                    "datasourceName", binding.getDataSourceName() == null ? targetNeed : binding.getDataSourceName(),
                    "boundParams", List.copyOf(boundParams.keySet()));
        }
        List<String> existing = schema.jdbc().queryForList(
                "SELECT upper(tech_name) FROM rm_variable WHERE template_id = :tid",
                new MapSqlParameterSource("tid", templateId), String.class);
        Set<String> existingSet = new LinkedHashSet<>(existing);

        int added = 0;
        List<String> discovered = new ArrayList<>();
        Map<String, Object> firstRow = sampleRows.get(0);
        int rank = existing.size();
        String dsLabel = binding.getDataSourceName() == null ? targetNeed : binding.getDataSourceName();

        String metaColKey = findKeyIgnoreCase(firstRow, "column_name", "tech_name", "field_name");
        if (metaColKey != null) {
            String typeKey = findKeyIgnoreCase(firstRow, "value_type", "data_type", "type");
            String labelKey = findKeyIgnoreCase(firstRow, "name", "business_label", "label", "display_name");
            String catKey = findKeyIgnoreCase(firstRow, "category", "field_group");
            String descKey = findKeyIgnoreCase(firstRow, "description", "comment", "remarks");
            String unitKey = findKeyIgnoreCase(firstRow, "unit");

            for (Map<String, Object> row : sampleRows) {
                String colName = row.get(metaColKey) == null ? "" : String.valueOf(row.get(metaColKey)).trim();
                if (colName.isEmpty()) continue;
                discovered.add(colName);
                if (!TECH_NAME.matcher(colName).matches() || !existingSet.add(colName.toUpperCase(Locale.ROOT))) {
                    continue;
                }
                String vType = mapSqlTypeToValueType(typeKey == null ? null : row.get(typeKey));
                String label = labelKey != null && row.get(labelKey) != null && !String.valueOf(row.get(labelKey)).isBlank()
                        ? String.valueOf(row.get(labelKey)).trim() : humanize(colName);
                String cat = catKey != null && row.get(catKey) != null && !String.valueOf(row.get(catKey)).isBlank()
                        ? String.valueOf(row.get(catKey)).trim() : "Uncurated";
                String desc = descKey != null && row.get(descKey) != null
                        ? trimOrNull(String.valueOf(row.get(descKey))) : "Discovered from metadata SQL (uncurated)";
                String unit = unitKey != null && row.get(unitKey) != null
                        ? trimOrNull(String.valueOf(row.get(unitKey))) : null;

                insertVariable(templateId, (String) tpl.get("tech_name"),
                        new VariableInput(colName, label, desc, cat, unit, "INPUT", vType,
                                null, false, null, null, null, "HIDDEN", null, null, null, null),
                        rank++);
                added++;
            }
            return Map.of(
                    "added", added,
                    "columns", discovered,
                    "mode", "metadata",
                    "datasourceName", dsLabel,
                    "boundParams", List.copyOf(boundParams.keySet()));
        }

        for (Map.Entry<String, Object> col : firstRow.entrySet()) {
            String colName = col.getKey();
            discovered.add(colName);
            if (!TECH_NAME.matcher(colName).matches()
                    || !existingSet.add(colName.toUpperCase(Locale.ROOT))) {
                continue;
            }
            Set<String> samples = new LinkedHashSet<>();
            boolean numeric = col.getValue() instanceof Number;
            for (Map<String, Object> row : sampleRows) {
                Object val = row.get(colName);
                if (val != null) {
                    if (val instanceof Number) numeric = true;
                    String s = String.valueOf(val).trim();
                    if (!s.isEmpty() && samples.size() < 5) samples.add(s);
                }
            }
            insertVariable(templateId, (String) tpl.get("tech_name"),
                    new VariableInput(colName, humanize(colName), "Discovered from dataset column (uncurated)",
                            "Uncurated", null, "INPUT", numeric ? "NUMBER" : "TEXT",
                            null, false, null, null, null,
                            "HIDDEN", null, List.copyOf(samples), null, null),
                    rank++);
            added++;
        }
        return Map.of(
                "added", added,
                "columns", discovered,
                "mode", "data",
                "datasourceName", dsLabel,
                "boundParams", List.copyOf(boundParams.keySet()));
    }

    /**
     * Builds the safe named-parameter map for parameterized template SQL queries.
     * Combines template default {@code queryParams}, per-request overrides, and standard
     * multi-tenant placeholders ({@code :tenantId}, {@code :tenantKey}, {@code :limit}, {@code :recordId}).
     */
    public static Map<String, Object> buildSqlParameters(String defaultParamsJson,
                                                         Map<String, String> overrides,
                                                         String tenantId,
                                                         String recordId,
                                                         int defaultLimit) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, String> defaults = CanonicalCodec.readStringMap(defaultParamsJson);
        defaults.forEach((k, v) -> {
            if (k != null && !k.isBlank()) out.put(k.trim(), v);
        });
        if (overrides != null) {
            overrides.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null) out.put(k.trim(), v);
            });
        }
        if (tenantId != null && !tenantId.isBlank()) {
            out.put("tenantId", tenantId.trim());
            out.put("tenantKey", tenantId.trim());
        } else {
            out.putIfAbsent("tenantId", "");
            out.putIfAbsent("tenantKey", out.get("tenantId"));
        }
        if (recordId != null && !recordId.isBlank()) {
            out.put("recordId", recordId.trim());
        }
        int limitVal = defaultLimit;
        Object rawLimit = out.get("limit");
        if (rawLimit instanceof Number n) {
            limitVal = n.intValue();
        } else if (rawLimit instanceof String s && !s.isBlank()) {
            try {
                limitVal = Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        out.put("limit", Math.max(1, Math.min(limitVal, 5000)));
        return out;
    }

    private static boolean isMetadataCatalogQuery(String sql) {
        if (sql == null) return false;
        String low = sql.toLowerCase(Locale.ROOT);
        return low.contains("information_schema.")
                || low.contains("pg_catalog.")
                || low.contains("pg_attribute")
                || low.contains("all_tab_columns")
                || low.contains("user_tab_columns")
                || low.contains("sys.columns");
    }

    private static String serializeQueryParams(Map<String, String> params) {
        if (params == null || params.isEmpty()) return null;
        Map<String, String> cleaned = new LinkedHashMap<>();
        params.forEach((k, v) -> {
            if (k != null && !k.isBlank()) {
                cleaned.put(k.trim(), v == null ? "" : v.trim());
            }
        });
        return cleaned.isEmpty() ? null : CanonicalCodec.toJson(cleaned);
    }

    private static String findKeyIgnoreCase(Map<String, Object> row, String... candidates) {
        for (String cand : candidates) {
            for (String k : row.keySet()) {
                if (k != null && k.equalsIgnoreCase(cand)) return k;
            }
        }
        return null;
    }

    static String mapSqlTypeToValueType(Object rawType) {
        if (rawType == null) return "TEXT";
        String t = String.valueOf(rawType).trim().toUpperCase(Locale.ROOT);
        if (t.equals("NUMBER") || t.equals("OPTION") || t.equals("LIST") || t.equals("SCORE") || t.equals("TEXT")) {
            return t;
        }
        if (t.contains("INT") || t.contains("NUM") || t.contains("DEC") || t.contains("FLOAT")
                || t.contains("DOUBLE") || t.contains("REAL") || t.contains("MONEY") || t.contains("SERIAL")) {
            return "NUMBER";
        }
        return "TEXT";
    }

    @Transactional
    public void retire(long templateId) {
        loadRow(templateId);
        schema.jdbc().update("UPDATE rm_template SET retired_at = :now WHERE id = :id",
                new MapSqlParameterSource("id", templateId).addValue("now", Timestamp.from(Instant.now())));
    }

    public Map<String, Object> loadRow(long templateId) {
        List<Map<String, Object>> rows = schema.jdbc().queryForList("""
                SELECT t.*,
                       (SELECT count(*) FROM rm_variable v WHERE v.template_id = t.id AND v.active = true) AS variable_count,
                       (SELECT count(*) FROM rm_variable v WHERE v.template_id = t.id AND v.active = true AND v.visibility <> 'HIDDEN') AS curated_count,
                       (SELECT count(*) FROM rm_variable v WHERE v.template_id = t.id AND v.active = true AND v.visibility = 'HIDDEN') AS hidden_count,
                       (SELECT count(*) FROM rm_field_pack fp WHERE fp.template_id = t.id) AS pack_count,
                       (SELECT count(*) FROM rm_rule_set rs WHERE rs.template_id = t.id AND rs.retired_at IS NULL) AS rule_set_count
                  FROM rm_template t
                 WHERE t.id = :id
                """, new MapSqlParameterSource("id", templateId));
        if (rows.isEmpty()) {
            throw new NoSuchElementException("Template " + templateId + " not found.");
        }
        return rows.get(0);
    }

    // ---------------------------------------------------------------- Helpers

    private void insertVariable(long templateId, String templateTechName, VariableInput v, int rank) {
        if (v == null || v.techName() == null || !TECH_NAME.matcher(v.techName().trim()).matches()) {
            throw new IllegalArgumentException("Every variable needs a valid technical name (letters, digits, _ or .).");
        }
        String techName = v.techName().trim();
        String name = v.name() == null || v.name().isBlank() ? humanize(techName) : v.name().trim();
        String ioType = v.ioType() == null ? "INPUT" : v.ioType().trim().toUpperCase(Locale.ROOT);
        String valueType = v.valueType() == null ? "TEXT" : v.valueType().trim().toUpperCase(Locale.ROOT);
        String visibility = normalizeVisibility(v.visibility());
        String outputRole = normalizeOutputRole(v.outputRole());
        if (outputRole != null && !"OUTPUT".equals(ioType)) {
            throw new ValidationException(List.of(new Violation("outputRole",
                    "Output role can only be set on variables with ioType OUTPUT.")));
        }
        if ("DECISION".equals(outputRole)) {
            enforceSingleDecision(templateId, null);
        }
        if (!IO_TYPES.contains(ioType)) {
            throw new IllegalArgumentException("Unsupported ioType '" + v.ioType() + "'. Use INPUT, OUTPUT, or SCORE.");
        }
        if (!VALUE_TYPES.contains(valueType)) {
            throw new IllegalArgumentException("Unsupported valueType '" + v.valueType()
                    + "'. Use TEXT, NUMBER, LIST, OPTION, or SCORE.");
        }

        Integer dup = schema.jdbc().queryForObject(
                "SELECT count(*) FROM rm_variable WHERE template_id = :tid AND upper(tech_name) = upper(:tech)",
                new MapSqlParameterSource("tid", templateId).addValue("tech", techName), Integer.class);
        if (dup != null && dup > 0) {
            throw new IllegalStateException("Variable '" + techName + "' already exists in this template.");
        }

        Long listId = v.listId();
        if ("OPTION".equals(valueType) && listId == null) {
            if (v.options() == null || v.options().isEmpty()) {
                throw new IllegalArgumentException("OPTION variable '" + techName + "' requires options or a listId.");
            }
            List<ValueListService.EntryInput> optionEntries = v.options().stream()
                    .map(o -> new ValueListService.EntryInput(o.techValue(), o.label(), null, o.color(), o.meaning()))
                    .toList();
            listId = valueLists.createOptionList(templateTechName + "." + techName, v.description(), optionEntries);
        }

        String opsJson = (v.allowedOperators() != null && !v.allowedOperators().isEmpty())
                ? CanonicalCodec.toJson(v.allowedOperators()) : null;
        String samplesJson = (v.sampleValues() != null && !v.sampleValues().isEmpty())
                ? CanonicalCodec.toJson(v.sampleValues()) : null;

        KeyHolder kh = new GeneratedKeyHolder();
        schema.jdbc().update("""
                INSERT INTO rm_variable
                    (uuid, template_id, tech_name, name, description, category, unit,
                     io_type, value_type, list_id, required, active, visibility, deprecated,
                     allowed_operators, sample_values, output_role, score_min, score_max, rank)
                VALUES
                    (:uuid, :tid, :tech, :name, :desc, :cat, :unit,
                     :ioType, :valType, :listId, :req, true, :vis, false,
                     :ops, :samples, :outputRole, :sMin, :sMax, :rank)
                """,
                new MapSqlParameterSource()
                        .addValue("uuid", UUID.randomUUID().toString())
                        .addValue("tid", templateId)
                        .addValue("tech", techName)
                        .addValue("name", name)
                        .addValue("desc", trimOrNull(v.description()))
                        .addValue("cat", trimOrNull(v.category()))
                        .addValue("unit", trimOrNull(v.unit()))
                        .addValue("ioType", ioType)
                        .addValue("valType", valueType)
                        .addValue("listId", listId)
                        .addValue("req", Boolean.TRUE.equals(v.required()))
                        .addValue("vis", visibility)
                        .addValue("ops", opsJson)
                        .addValue("samples", samplesJson)
                        .addValue("outputRole", outputRole)
                        .addValue("sMin", v.scoreMin())
                        .addValue("sMax", v.scoreMax())
                        .addValue("rank", rank),
                kh, new String[]{"id"});

        long varId = requireKey(kh);
        if (v.entitledTenants() != null) {
            for (String t : v.entitledTenants()) {
                if (t != null && !t.isBlank()) {
                    grantDirectEntitlement(varId, t.trim());
                }
            }
        }
    }

    private void grantDirectEntitlement(long variableId, String tenantId) {
        Integer exists = schema.jdbc().queryForObject(
                "SELECT count(*) FROM rm_variable_entitlement WHERE variable_id = :vid AND tenant_id = :tid",
                new MapSqlParameterSource("vid", variableId).addValue("tid", tenantId), Integer.class);
        if (exists == null || exists == 0) {
            schema.jdbc().update(
                    "INSERT INTO rm_variable_entitlement (variable_id, tenant_id) VALUES (:vid, :tid)",
                    new MapSqlParameterSource("vid", variableId).addValue("tid", tenantId));
        }
    }

    private void addVariableToPack(long packId, long variableId) {
        Integer exists = schema.jdbc().queryForObject(
                "SELECT count(*) FROM rm_field_pack_variable WHERE pack_id = :pid AND variable_id = :vid",
                new MapSqlParameterSource("pid", packId).addValue("vid", variableId), Integer.class);
        if (exists == null || exists == 0) {
            schema.jdbc().update(
                    "INSERT INTO rm_field_pack_variable (pack_id, variable_id) VALUES (:pid, :vid)",
                    new MapSqlParameterSource("pid", packId).addValue("vid", variableId));
        }
    }

    private void verifyPackBelongsToTemplate(long templateId, long packId) {
        Integer cnt = schema.jdbc().queryForObject(
                "SELECT count(*) FROM rm_field_pack WHERE id = :pid AND template_id = :tid",
                new MapSqlParameterSource("pid", packId).addValue("tid", templateId), Integer.class);
        if (cnt == null || cnt == 0) {
            throw new NoSuchElementException("Field pack " + packId + " not found in template " + templateId + ".");
        }
    }

    private long findVariableId(long templateId, String techName) {
        List<Long> ids = schema.jdbc().queryForList(
                "SELECT id FROM rm_variable WHERE template_id = :tid AND upper(tech_name) = upper(:tech)",
                new MapSqlParameterSource("tid", templateId).addValue("tech", techName), Long.class);
        if (ids.isEmpty()) {
            throw new NoSuchElementException("Variable '" + techName + "' not found in template " + templateId + ".");
        }
        return ids.get(0);
    }

    private Map<Long, List<String>> loadDirectEntitlements(long templateId) {
        List<Map<String, Object>> rows = schema.jdbc().queryForList("""
                SELECT ve.variable_id, ve.tenant_id
                  FROM rm_variable_entitlement ve
                  JOIN rm_variable v ON v.id = ve.variable_id
                 WHERE v.template_id = :tid
                 ORDER BY ve.tenant_id
                """, new MapSqlParameterSource("tid", templateId));
        Map<Long, List<String>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            out.computeIfAbsent(((Number) r.get("variable_id")).longValue(), k -> new ArrayList<>())
                    .add((String) r.get("tenant_id"));
        }
        return out;
    }

    private Map<Long, List<Long>> loadPackMemberships(long templateId) {
        List<Map<String, Object>> rows = schema.jdbc().queryForList("""
                SELECT fpv.variable_id, fpv.pack_id
                  FROM rm_field_pack_variable fpv
                  JOIN rm_field_pack fp ON fp.id = fpv.pack_id
                 WHERE fp.template_id = :tid
                """, new MapSqlParameterSource("tid", templateId));
        Map<Long, List<Long>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            out.computeIfAbsent(((Number) r.get("variable_id")).longValue(), k -> new ArrayList<>())
                    .add(((Number) r.get("pack_id")).longValue());
        }
        return out;
    }

    private Map<Long, List<String>> loadTenantGrantingPacks(long templateId, String tenantId) {
        List<Map<String, Object>> rows = schema.jdbc().queryForList("""
                SELECT fpv.variable_id, fp.name
                  FROM rm_field_pack_variable fpv
                  JOIN rm_field_pack fp ON fp.id = fpv.pack_id
                  JOIN rm_tenant_field_pack tfp ON tfp.pack_id = fp.id
                 WHERE fp.template_id = :tid AND tfp.tenant_id = :tenantId
                 ORDER BY fp.name
                """, new MapSqlParameterSource("tid", templateId).addValue("tenantId", tenantId));
        Map<Long, List<String>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            out.computeIfAbsent(((Number) r.get("variable_id")).longValue(), k -> new ArrayList<>())
                    .add((String) r.get("name"));
        }
        return out;
    }

    private Map<String, Object> toVariableDto(Map<String, Object> r,
                                              Map<Long, List<String>> directTenantsByVar,
                                              Map<Long, List<Long>> packsByVar,
                                              String grantSource) {
        long id = ((Number) r.get("id")).longValue();
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", id);
        v.put("uuid", r.get("uuid"));
        v.put("techName", r.get("tech_name"));
        v.put("name", r.get("name"));
        v.put("description", r.get("description"));
        v.put("category", r.get("category"));
        v.put("unit", r.get("unit"));
        v.put("ioType", r.get("io_type"));
        v.put("valueType", r.get("value_type"));
        Long listId = r.get("list_id") instanceof Number n ? n.longValue() : null;
        v.put("listId", listId);
        v.put("listName", r.get("list_name"));
        v.put("listMatchMode", r.get("list_match_mode"));
        v.put("required", Boolean.TRUE.equals(r.get("required")));
        v.put("active", Boolean.TRUE.equals(r.get("active")));
        v.put("visibility", normalizeVisibility((String) r.get("visibility")));
        v.put("deprecated", Boolean.TRUE.equals(r.get("deprecated")));
        v.put("allowedOperators", readStringList((String) r.get("allowed_operators")));
        v.put("sampleValues", readStringList((String) r.get("sample_values")));
        v.put("outputRole", r.get("output_role"));
        v.put("scoreMin", r.get("score_min"));
        v.put("scoreMax", r.get("score_max"));
        if (!directTenantsByVar.isEmpty() || grantSource == null) {
            v.put("entitledTenants", directTenantsByVar.getOrDefault(id, List.of()));
            v.put("fieldPackIds", packsByVar.getOrDefault(id, List.of()));
        }
        if (grantSource != null) {
            v.put("grantSource", grantSource);
        }
        if (listId != null && ("OPTION".equals(r.get("value_type")) || "LIST".equals(r.get("value_type")))) {
            v.put("options", valueLists.entriesOf(listId));
        }
        return v;
    }

    private static boolean ruleUsesVariable(CanonicalRule rule, String upperTech) {
        for (var c : rule.conditions()) {
            if (c.variable() != null && upperTech.equalsIgnoreCase(c.variable().techName())) return true;
        }
        for (var a : rule.actions()) {
            if (a.variable() != null && upperTech.equalsIgnoreCase(a.variable().techName())) return true;
        }
        for (var s : rule.scores()) {
            if (s.variable() != null && upperTech.equalsIgnoreCase(s.variable().techName())) return true;
        }
        return false;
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

    private void enforceSingleDecision(long templateId, Long excludingVarId) {
        var params = new MapSqlParameterSource("tid", templateId);
        String exclude = "";
        if (excludingVarId != null) {
            exclude = " AND id <> :excl";
            params.addValue("excl", excludingVarId);
        }
        List<String> existing = schema.jdbc().queryForList(
                "SELECT tech_name FROM rm_variable WHERE template_id = :tid AND output_role = 'DECISION'" + exclude,
                params, String.class);
        if (!existing.isEmpty()) {
            throw new ValidationException(List.of(new Violation("outputRole",
                    "A template can have at most one DECISION output ('" + existing.get(0) + "' is already DECISION).")));
        }
    }

    private static Map<String, Object> resolveDecisionFromVariables(List<Map<String, Object>> vars) {
        for (Map<String, Object> v : vars) {
            if ("OUTPUT".equals(v.get("ioType")) && "DECISION".equals(v.get("outputRole"))) {
                Map<String, Object> copy = new LinkedHashMap<>(v);
                copy.put("suggested", false);
                return copy;
            }
        }
        List<Map<String, Object>> optionOutputs = vars.stream()
                .filter(v -> "OUTPUT".equals(v.get("ioType")) && "OPTION".equals(v.get("valueType")))
                .toList();
        if (optionOutputs.size() == 1) {
            Map<String, Object> copy = new LinkedHashMap<>(optionOutputs.get(0));
            copy.put("suggested", true);
            return copy;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> computeOutputChecks(List<Map<String, Object>> vars) {
        List<Map<String, Object>> checks = new ArrayList<>();
        List<Map<String, Object>> explicit = vars.stream()
                .filter(v -> "OUTPUT".equals(v.get("ioType")) && "DECISION".equals(v.get("outputRole")))
                .toList();
        Map<String, Object> resolved = resolveDecisionFromVariables(vars);

        if (explicit.size() == 1) {
            checks.add(Map.of("state", "OK", "text", "One decision output: " + explicit.get(0).get("name") + "."));
        } else if (explicit.isEmpty() && resolved != null) {
            checks.add(Map.of("state", "WARN", "text",
                    "Suggested decision output: " + resolved.get("name") + " (confirm role as DECISION)."));
        } else {
            checks.add(Map.of("state", "MISSING", "text", "No output is assigned the DECISION role yet."));
        }

        if (resolved != null) {
            List<Map<String, Object>> opts = (List<Map<String, Object>>) resolved.getOrDefault("options", List.of());
            long missingMeanings = opts.stream().filter(o -> o.get("meaning") == null).count();
            if (opts.isEmpty()) {
                checks.add(Map.of("state", "MISSING", "text", "Decision output has no options defined."));
            } else if (missingMeanings > 0) {
                checks.add(Map.of("state", "MISSING", "text",
                        missingMeanings + " decision option(s) have no meaning (defaulting to NEUTRAL)."));
            } else {
                checks.add(Map.of("state", "OK", "text", "Every decision option has a meaning."));
            }
        }
        return checks;
    }

    private static String normalizeOutputRole(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String up = raw.trim().toUpperCase(Locale.ROOT);
        if (!OUTPUT_ROLES.contains(up)) {
            throw new ValidationException(List.of(new Violation("outputRole",
                    "Unsupported outputRole '" + raw + "'. Use DECISION, OUTPUT, or HINT.")));
        }
        return up;
    }

    private static String normalizeVisibility(String raw) {
        if (raw == null || raw.isBlank()) return "GLOBAL";
        String up = raw.trim().toUpperCase(Locale.ROOT);
        if (!VISIBILITIES.contains(up)) {
            throw new IllegalArgumentException("Unsupported visibility '" + raw + "'. Use HIDDEN, GLOBAL, or RESTRICTED.");
        }
        return up;
    }

    private static Map<String, Object> toTemplateSummary(Map<String, Object> r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", ((Number) r.get("id")).longValue());
        out.put("uuid", r.get("uuid"));
        out.put("techName", r.get("tech_name"));
        out.put("name", r.get("name"));
        out.put("purpose", r.get("purpose"));
        out.put("description", r.get("description"));
        out.put("eventTable", r.get("event_table"));
        out.put("eventIdColumn", r.get("event_id_column"));
        out.put("eventTimeColumn", r.get("event_time_column"));
        out.put("columnQuery", r.get("column_query"));
        out.put("datasourceKey", r.get("datasource_key"));
        out.put("eventQuery", r.get("event_query"));
        out.put("eventByIdQuery", r.get("event_by_id_query"));
        out.put("queryParams", CanonicalCodec.readStringMap((String) r.get("query_params_json")));
        out.put("retired", r.get("retired_at") != null);
        out.put("variableCount", r.get("variable_count") instanceof Number n ? n.intValue() : 0);
        out.put("curatedCount", r.get("curated_count") instanceof Number n ? n.intValue() : 0);
        out.put("hiddenCount", r.get("hidden_count") instanceof Number n ? n.intValue() : 0);
        out.put("packCount", r.get("pack_count") instanceof Number n ? n.intValue() : 0);
        out.put("ruleSetCount", r.get("rule_set_count") instanceof Number n ? n.intValue() : 0);
        out.put("createdBy", r.get("created_by"));
        out.put("createdAt", r.get("created_at"));
        out.put("updatedAt", r.get("updated_at"));
        return out;
    }

    private static String slugTechName(String name) {
        String cleaned = name.replaceAll("[^A-Za-z0-9_.]+", "_").replaceAll("^_+|_+$", "");
        if (cleaned.isEmpty() || !Character.isLetter(cleaned.charAt(0))) {
            cleaned = "tpl_" + cleaned;
        }
        return cleaned.length() > 120 ? cleaned.substring(0, 120) : cleaned;
    }

    private static String humanize(String techName) {
        String[] parts = techName.replace('.', '_').split("_+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0)))
              .append(p.substring(1).toLowerCase(Locale.ROOT));
        }
        return sb.isEmpty() ? techName : sb.toString();
    }

    private static long requireKey(KeyHolder kh) {
        Number key = kh.getKey();
        if (key == null) throw new IllegalStateException("Database did not return generated primary key.");
        return key.longValue();
    }

    private static String trimOrNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
