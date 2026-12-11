package ai.octryx.capisco.modules.rulemanager.web;

import ai.octryx.capisco.modules.rulemanager.service.SimulationService;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.CreateTestCaseRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.ExplainRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.ReplayRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.SampleEventRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService.TelemetryRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/rule-manager")
public class SimulationController {

    private final SimulationService simulation;

    public SimulationController(SimulationService simulation) {
        this.simulation = simulation;
    }

    @PostMapping("/simulation/explain")
    public Map<String, Object> explain(@RequestBody ExplainRequest req) {
        return simulation.explain(req);
    }

    @PostMapping("/simulation/replay")
    public Map<String, Object> replay(@RequestBody ReplayRequest req) {
        return simulation.replay(req);
    }

    @PostMapping("/simulation/telemetry")
    public Map<String, Object> telemetry(@RequestBody TelemetryRequest req) {
        return simulation.telemetry(req);
    }

    @GetMapping("/rule-sets/{id}/simulation/runs")
    public List<Map<String, Object>> runs(@PathVariable("id") long id,
                                          @RequestParam(name = "limit", defaultValue = "25") int limit) {
        return simulation.listRuns(id, limit);
    }

    @GetMapping("/rule-sets/{id}/test-cases")
    public List<Map<String, Object>> listTestCases(@PathVariable("id") long id) {
        return simulation.listTestCases(id);
    }

    @PostMapping("/rule-sets/{id}/test-cases")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createTestCase(@PathVariable("id") long id,
                                              @RequestBody CreateTestCaseRequest req) {
        return simulation.createTestCase(id, req);
    }

    @DeleteMapping("/rule-sets/{id}/test-cases/{uuid}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteTestCase(@PathVariable("id") long id, @PathVariable("uuid") String uuid) {
        simulation.deleteTestCase(id, uuid);
    }

    @PostMapping("/rule-sets/{id}/test-cases/run")
    public Map<String, Object> runTestCases(
            @PathVariable("id") long id,
            @RequestParam(name = "publicationId", required = false) Long publicationId,
            @RequestParam(name = "draftId", required = false) Long draftId) {
        return simulation.runTestCases(id, publicationId, draftId);
    }

    @GetMapping("/rule-sets/{id}/sample-events")
    public List<Map<String, Object>> listSampleEvents(
            @PathVariable("id") long id,
            @RequestParam(name = "q", required = false) String q) {
        return simulation.listSampleEvents(id, q);
    }

    @PostMapping("/rule-sets/{id}/sample-events")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> upsertSampleEvent(@PathVariable("id") long id,
                                                 @RequestBody SampleEventRequest req) {
        return simulation.upsertSampleEvent(id, req);
    }

    @PostMapping("/rule-sets/{id}/sample-events/batch")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> upsertSampleEventsBatch(@PathVariable("id") long id,
                                                       @RequestBody List<SampleEventRequest> items) {
        return simulation.upsertSampleEventsBatch(id, items);
    }

    @DeleteMapping("/rule-sets/{id}/sample-events/{eventId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSampleEvent(@PathVariable("id") long id, @PathVariable("eventId") String eventId) {
        simulation.deleteSampleEvent(id, eventId);
    }
}
