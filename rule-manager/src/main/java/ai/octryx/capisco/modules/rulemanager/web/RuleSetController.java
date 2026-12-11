package ai.octryx.capisco.modules.rulemanager.web;

import ai.octryx.capisco.modules.rulemanager.canonical.CanonicalCodec.DiffResult;
import ai.octryx.capisco.modules.rulemanager.engine.RuleQualityAnalyzer.QualityReport;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService.CleanFamilyRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService.CleanSweepRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService.ImportRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleQualityService.MergeRulesRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.BulkActionRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.CheckRuleRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.CreateRuleSetRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.GatherGroupRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.MoveBlockRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.MoveRuleRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.MoveToGroupRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.PublishRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.ReorderRulesRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.ReviewRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.SaveRuleRequest;
import ai.octryx.capisco.modules.rulemanager.service.RuleSetService.UpdateRuleSetRequest;
import ai.octryx.capisco.modules.rulemanager.service.SimulationService;
import ai.octryx.capisco.modules.rulemanager.tenant.TenantAccess;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/rule-manager")
public class RuleSetController {

    private final RuleSetService ruleSets;
    private final RuleQualityService quality;
    private final TenantAccess tenants;
    private SimulationService simulation;

    public RuleSetController(RuleSetService ruleSets, RuleQualityService quality, TenantAccess tenants) {
        this.ruleSets = ruleSets;
        this.quality = quality;
        this.tenants = tenants;
    }

    @Autowired(required = false)
    public void setSimulation(SimulationService simulation) {
        this.simulation = simulation;
    }

    @GetMapping("/tenants")
    public List<TenantAccess.TenantView> tenants() {
        return tenants.visibleTenants();
    }

    @GetMapping("/health-summary")
    public Map<String, Object> healthSummary() {
        return ruleSets.healthSummary();
    }

    @GetMapping("/rule-sets")
    public List<Map<String, Object>> list(
            @RequestParam(name = "tenantId", required = false) String tenantId,
            @RequestParam(name = "includeRetired", defaultValue = "false") boolean includeRetired) {
        return ruleSets.list(tenantId, includeRetired);
    }

    @GetMapping("/rule-sets/{id}")
    public Map<String, Object> workspace(@PathVariable("id") long id) {
        return ruleSets.getWorkspace(id);
    }

    @PostMapping("/rule-sets")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@RequestBody CreateRuleSetRequest req) {
        return ruleSets.create(req);
    }

    @PutMapping("/rule-sets/{id}")
    public Map<String, Object> update(@PathVariable("id") long id, @RequestBody UpdateRuleSetRequest req) {
        return ruleSets.update(id, req);
    }

    @PostMapping("/rule-sets/{id}/retire")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void retire(@PathVariable("id") long id) {
        ruleSets.retire(id);
    }

    @PostMapping("/rule-sets/{id}/draft")
    public Map<String, Object> openDraft(@PathVariable("id") long id) {
        return ruleSets.openOrGetDraft(id);
    }

    @DeleteMapping("/rule-sets/{id}/draft")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void discardDraft(@PathVariable("id") long id) {
        ruleSets.discardDraft(id);
    }

    @PostMapping("/rule-sets/{id}/draft/rules")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> addRule(@PathVariable("id") long id, @RequestBody SaveRuleRequest req) {
        return ruleSets.addRule(id, req);
    }

    @PutMapping("/rule-sets/{id}/draft/rules/{ruleUuid}")
    public Map<String, Object> updateRule(@PathVariable("id") long id,
                                          @PathVariable("ruleUuid") String ruleUuid,
                                          @RequestBody SaveRuleRequest req) {
        return ruleSets.updateRule(id, ruleUuid, req);
    }

    @PostMapping("/rule-sets/{id}/draft/rules/{ruleUuid}/duplicate")
    public Map<String, Object> duplicateRule(@PathVariable("id") long id,
                                             @PathVariable("ruleUuid") String ruleUuid) {
        return ruleSets.duplicateRule(id, ruleUuid);
    }

    @DeleteMapping("/rule-sets/{id}/draft/rules/{ruleUuid}")
    public Map<String, Object> deleteRule(@PathVariable("id") long id,
                                          @PathVariable("ruleUuid") String ruleUuid) {
        return ruleSets.deleteRule(id, ruleUuid);
    }

    @PostMapping("/rule-sets/{id}/draft/move")
    public Map<String, Object> moveRule(@PathVariable("id") long id, @RequestBody MoveRuleRequest req) {
        return ruleSets.moveRule(id, req);
    }

    @PostMapping("/rule-sets/{id}/draft/move-to-group")
    public Map<String, Object> moveRuleToGroup(@PathVariable("id") long id, @RequestBody MoveToGroupRequest req) {
        return ruleSets.moveRuleToGroup(id, req);
    }

    @PostMapping("/rule-sets/{id}/draft/groups/gather")
    public Map<String, Object> gatherGroup(@PathVariable("id") long id, @RequestBody GatherGroupRequest req) {
        return ruleSets.gatherGroup(id, req);
    }

    @PostMapping("/rule-sets/{id}/draft/move-block")
    public Map<String, Object> moveBlock(@PathVariable("id") long id, @RequestBody MoveBlockRequest req) {
        return ruleSets.moveBlock(id, req);
    }

    @PostMapping("/rule-sets/{id}/draft/reorder")
    public Map<String, Object> reorderRules(@PathVariable("id") long id, @RequestBody ReorderRulesRequest req) {
        return ruleSets.reorderRules(id, req);
    }

    @PostMapping("/rule-sets/{id}/draft/bulk")
    public Map<String, Object> bulkDraftAction(@PathVariable("id") long id, @RequestBody BulkActionRequest req) {
        return ruleSets.bulkDraftAction(id, req);
    }

    @PostMapping("/rule-sets/{id}/draft/check-rule")
    public Map<String, Object> checkRule(@PathVariable("id") long id, @RequestBody CheckRuleRequest req) {
        return ruleSets.checkRuleShadowing(id, req);
    }

    @GetMapping("/rule-sets/{id}/rules/{ruleUuid}/history")
    public List<Map<String, Object>> ruleHistory(
            @PathVariable("id") long id,
            @PathVariable("ruleUuid") String ruleUuid,
            @RequestParam(name = "ruleNumber", required = false) Integer ruleNumber) {
        return ruleSets.ruleHistory(id, ruleUuid, ruleNumber);
    }

    @GetMapping("/rule-sets/{id}/publish-check")
    @SuppressWarnings("unchecked")
    public Map<String, Object> publishCheck(@PathVariable("id") long id) {
        Map<String, Object> ws = ruleSets.getWorkspace(id);
        Map<String, Object> draft = (Map<String, Object>) ws.get("draft");
        if (draft == null) {
            throw new IllegalStateException("No open draft to check.");
        }
        long draftId = ((Number) draft.get("id")).longValue();
        Long activePubId = ws.get("activePublicationId") instanceof Number n ? n.longValue() : null;
        DiffResult diff = ruleSets.diff(id, activePubId, null, true);
        QualityReport qr = quality.analyze(id);

        Map<String, Object> testRun = simulation != null ? simulation.runTestCases(id, null, draftId) : null;
        int failedTests = testRun != null && testRun.get("failed") instanceof Number n ? n.intValue() : 0;
        long oversized = qr.findings().stream().filter(f -> "OVERSIZED_INLINE".equals(f.kind())).count();
        long shadowed = qr.findings().stream().filter(f -> "SHADOWED_RULE".equals(f.kind())).count();
        long expired = qr.findings().stream().filter(f -> "EXPIRED_RULE".equals(f.kind())).count();

        List<String> blockers = new ArrayList<>();
        if (failedTests > 0) blockers.add(failedTests + " regression test(s) failed against the open draft.");
        if (oversized > 0) blockers.add(oversized + " rule(s) exceed the 256 inline value limit.");

        List<String> warnings = new ArrayList<>();
        if (shadowed > 0) warnings.add(shadowed + " unreachable/shadowed rule(s) detected.");
        if (expired > 0) warnings.add(expired + " expired or soon-expiring rule(s) need review.");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ready", blockers.isEmpty());
        out.put("fourEyes", Boolean.TRUE.equals(ws.get("fourEyes")));
        out.put("diff", diff);
        out.put("testRun", testRun);
        out.put("qualityScore", qr.qualityScore());
        out.put("highFindings", qr.highCount());
        out.put("shadowedCount", shadowed);
        out.put("expiredCount", expired);
        out.put("oversizedCount", oversized);
        out.put("blockers", blockers);
        out.put("warnings", warnings);
        return out;
    }

    @PostMapping("/rule-sets/{id}/publish")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> publish(@PathVariable("id") long id,
                                       @RequestBody(required = false) PublishRequest req) {
        return ruleSets.publish(id, req);
    }

    @GetMapping("/rule-sets/{id}/publications")
    public List<Map<String, Object>> ruleSetPublications(
            @PathVariable("id") long id,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "limit", defaultValue = "200") int limit) {
        return ruleSets.listPublications(id, status, limit);
    }

    @GetMapping("/rule-sets/{id}/search")
    public List<Map<String, Object>> searchRules(@PathVariable("id") long id,
                                                 @RequestParam("q") String query) {
        return ruleSets.searchRules(id, query);
    }

    @GetMapping("/rule-sets/{id}/quality")
    public QualityReport quality(@PathVariable("id") long id) {
        return quality.analyze(id);
    }

    @PostMapping("/rule-sets/{id}/quality/merge")
    public Map<String, Object> mergeRules(@PathVariable("id") long id, @RequestBody MergeRulesRequest req) {
        return quality.mergeInDraft(id, req);
    }

    @PostMapping("/rule-sets/{id}/quality/clean-family")
    public Map<String, Object> cleanFamily(@PathVariable("id") long id, @RequestBody CleanFamilyRequest req) {
        return quality.cleanFamilyInDraft(id, req);
    }

    @PostMapping("/rule-sets/{id}/quality/clean-sweep")
    public Map<String, Object> cleanSweep(@PathVariable("id") long id,
                                          @RequestBody(required = false) CleanSweepRequest req) {
        return quality.safeCleanSweepInDraft(id, req);
    }

    @PostMapping("/rule-sets/{id}/import/preview")
    public Map<String, Object> previewImport(@PathVariable("id") long id, @RequestBody ImportRequest req) {
        return quality.previewImport(id, req);
    }

    @PostMapping("/rule-sets/{id}/import/apply")
    public Map<String, Object> applyImport(@PathVariable("id") long id, @RequestBody ImportRequest req) {
        return quality.applyImport(id, req);
    }

    @GetMapping("/rule-sets/{id}/export")
    public Map<String, Object> exportBundle(
            @PathVariable("id") long id,
            @RequestParam(name = "draft", defaultValue = "false") boolean useDraft) {
        return ruleSets.exportBundle(id, useDraft);
    }

    @GetMapping("/rule-sets/{id}/diff")
    public DiffResult diff(
            @PathVariable("id") long id,
            @RequestParam(name = "from", required = false) Long fromPublicationId,
            @RequestParam(name = "to", required = false) Long toPublicationId,
            @RequestParam(name = "toDraft", defaultValue = "false") boolean toDraft) {
        return ruleSets.diff(id, fromPublicationId, toPublicationId, toDraft);
    }

    @PostMapping("/rule-sets/{id}/publications/{pubId}/restore")
    public Map<String, Object> restorePublication(@PathVariable("id") long id,
                                                  @PathVariable("pubId") long pubId) {
        return ruleSets.restorePublicationAsDraft(id, pubId);
    }

    @GetMapping("/publications")
    public List<Map<String, Object>> allPublications(
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "limit", defaultValue = "200") int limit) {
        return ruleSets.listPublications(null, status, limit);
    }

    @GetMapping("/publications/{pubId}")
    public Map<String, Object> getPublication(@PathVariable("pubId") long pubId) {
        return ruleSets.getPublication(pubId);
    }

    @PostMapping("/publications/{pubId}/activate")
    public Map<String, Object> activate(@PathVariable("pubId") long pubId,
                                        @RequestBody(required = false) ReviewRequest req) {
        return ruleSets.activatePublication(pubId, req);
    }

    @PostMapping("/publications/{pubId}/reject")
    public Map<String, Object> reject(@PathVariable("pubId") long pubId,
                                      @RequestBody(required = false) ReviewRequest req) {
        return ruleSets.rejectPublication(pubId, req);
    }
}
