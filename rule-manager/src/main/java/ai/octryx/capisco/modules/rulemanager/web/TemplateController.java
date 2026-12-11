package ai.octryx.capisco.modules.rulemanager.web;

import ai.octryx.capisco.modules.rulemanager.service.TemplateService;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.BulkCurateRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.CreateFieldPackRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.CreateTemplateRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.RefreshColumnsRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.UpdateTemplateRequest;
import ai.octryx.capisco.modules.rulemanager.service.TemplateService.VariableInput;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/rule-manager/templates")
public class TemplateController {

    private final TemplateService templates;

    public TemplateController(TemplateService templates) {
        this.templates = templates;
    }

    @GetMapping
    public List<Map<String, Object>> list(@RequestParam(name = "includeRetired", defaultValue = "false") boolean includeRetired) {
        return templates.list(includeRetired);
    }

    @GetMapping("/datasources")
    public List<Map<String, Object>> listDataSources() {
        return templates.listDataSources();
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable("id") long id) {
        return templates.get(id);
    }

    @GetMapping("/{id}/preview")
    public Map<String, Object> previewForTenant(@PathVariable("id") long id,
                                                @RequestParam("tenantId") String tenantId) {
        return templates.previewForTenant(id, tenantId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@RequestBody CreateTemplateRequest req) {
        return templates.create(req);
    }

    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable("id") long id, @RequestBody UpdateTemplateRequest req) {
        return templates.update(id, req);
    }

    @PostMapping("/{id}/variables")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> addVariable(@PathVariable("id") long id, @RequestBody VariableInput req) {
        return templates.addVariable(id, req);
    }

    @PutMapping("/{id}/variables/{techName}")
    public Map<String, Object> updateVariable(@PathVariable("id") long id,
                                              @PathVariable("techName") String techName,
                                              @RequestBody VariableInput req) {
        return templates.updateVariable(id, techName, req);
    }

    @PostMapping("/{id}/variables/import")
    public Map<String, Object> importVariables(@PathVariable("id") long id,
                                               @RequestBody List<VariableInput> req) {
        return templates.importVariables(id, req);
    }

    @PostMapping("/{id}/variables/bulk")
    public Map<String, Object> bulkCurate(@PathVariable("id") long id, @RequestBody BulkCurateRequest req) {
        return templates.bulkCurate(id, req);
    }

    @PutMapping("/{id}/variables/{techName}/tenants")
    public Map<String, Object> setVariableTenants(@PathVariable("id") long id,
                                                  @PathVariable("techName") String techName,
                                                  @RequestBody List<String> tenantIds) {
        return templates.setVariableTenants(id, techName, tenantIds);
    }

    @GetMapping("/{id}/variables/{techName}/usage")
    public Map<String, Object> variableUsage(@PathVariable("id") long id,
                                             @PathVariable("techName") String techName,
                                             @RequestParam(name = "tenantId", required = false) String tenantId) {
        return templates.variableUsage(id, techName, tenantId);
    }

    @PostMapping("/{id}/variables/{techName}/active")
    public Map<String, Object> setVariableActive(@PathVariable("id") long id,
                                                 @PathVariable("techName") String techName,
                                                 @RequestBody Map<String, Boolean> body) {
        boolean active = body == null || Boolean.TRUE.equals(body.get("active"));
        return templates.setVariableActive(id, techName, active);
    }

    @DeleteMapping("/{id}/variables/{techName}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteVariable(@PathVariable("id") long id, @PathVariable("techName") String techName) {
        templates.deleteVariable(id, techName);
    }

    @PutMapping("/{id}/outputs/{techName}/role")
    public Map<String, Object> setOutputRole(@PathVariable("id") long id,
                                             @PathVariable("techName") String techName,
                                             @RequestBody Map<String, String> body) {
        return templates.setOutputRole(id, techName, body == null ? null : body.get("outputRole"));
    }

    @PutMapping("/{id}/outputs/{techName}/options")
    public Map<String, Object> updateOutputOptions(@PathVariable("id") long id,
                                                   @PathVariable("techName") String techName,
                                                   @RequestBody List<TemplateService.OptionInput> options) {
        return templates.updateOutputOptions(id, techName, options);
    }

    @GetMapping("/{id}/outputs/checks")
    public List<Map<String, Object>> outputChecks(@PathVariable("id") long id) {
        return templates.outputChecks(id);
    }

    @GetMapping("/{id}/packs")
    public List<Map<String, Object>> listPacks(@PathVariable("id") long id) {
        return templates.listFieldPacks(id);
    }

    @PostMapping("/{id}/packs")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createPack(@PathVariable("id") long id, @RequestBody CreateFieldPackRequest req) {
        return templates.createFieldPack(id, req);
    }

    @PutMapping("/{id}/packs/{packId}/variables")
    public List<Map<String, Object>> setPackVariables(@PathVariable("id") long id,
                                                      @PathVariable("packId") long packId,
                                                      @RequestBody List<Long> variableIds) {
        return templates.setFieldPackVariables(id, packId, variableIds);
    }

    @PutMapping("/{id}/packs/{packId}/tenants")
    public List<Map<String, Object>> setPackTenants(@PathVariable("id") long id,
                                                    @PathVariable("packId") long packId,
                                                    @RequestBody List<String> tenantIds) {
        return templates.setFieldPackTenants(id, packId, tenantIds);
    }

    @DeleteMapping("/{id}/packs/{packId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deletePack(@PathVariable("id") long id, @PathVariable("packId") long packId) {
        templates.deleteFieldPack(id, packId);
    }

    @PostMapping("/{id}/columns/refresh")
    public Map<String, Object> refreshColumns(@PathVariable("id") long id,
                                              @RequestBody(required = false) RefreshColumnsRequest req) {
        return templates.refreshColumns(id, req);
    }

    @PostMapping("/{id}/retire")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void retire(@PathVariable("id") long id) {
        templates.retire(id);
    }
}
