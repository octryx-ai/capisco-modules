package ai.octryx.capisco.modules.rulemanager.web;

import ai.octryx.capisco.modules.rulemanager.service.RuleSetService;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.SampleEventRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Machine-to-machine runtime API under {@code /api/rule-manager/runtime}.
 *
 * <p>External decision engines (such as {@code canonical-rule-engine}) pull active
 * rule sets and their referenced value lists (including {@code match_mode}) scoped to
 * the authenticated client's visible Capisco tenants, and can register representative
 * events/records so business analysts can immediately simulate and debug them in the UI.
 */
@RestController
@RequestMapping("/api/rule-manager/runtime/v1")
public class RuntimeController {

    private final RuleSetService ruleSets;
    private final SimulationService simulation;

    public RuntimeController(RuleSetService ruleSets, SimulationService simulation) {
        this.ruleSets = ruleSets;
        this.simulation = simulation;
    }

    @GetMapping("/rule-sets")
    public List<Map<String, Object>> listActive(@RequestParam(name = "tenantId", required = false) String tenantId) {
        return ruleSets.list(tenantId, false).stream()
                .filter(rs -> rs.get("activePublicationId") != null)
                .toList();
    }

    @GetMapping("/rule-sets/{id}/snapshot")
    public Map<String, Object> snapshot(@PathVariable("id") long id) {
        return ruleSets.runtimeSnapshot(id);
    }

    @GetMapping("/rule-sets/{id}/sample-events")
    public List<Map<String, Object>> listSampleEvents(
            @PathVariable("id") long id,
            @RequestParam(name = "q", required = false) String q) {
        return simulation.listSampleEvents(id, q);
    }

    @PostMapping("/rule-sets/{id}/sample-events")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> registerSampleEvent(@PathVariable("id") long id,
                                                   @RequestBody SampleEventRequest req) {
        return simulation.upsertSampleEvent(id, req);
    }

    @PostMapping("/rule-sets/{id}/sample-events/batch")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> registerSampleEventsBatch(@PathVariable("id") long id,
                                                         @RequestBody List<SampleEventRequest> items) {
        return simulation.upsertSampleEventsBatch(id, items);
    }
}
