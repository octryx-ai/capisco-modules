package ai.octryx.capisco.modules.rulemanager.web;

import ai.octryx.capisco.modules.rulemanager.engine.ListPatternMatcher;
import ai.octryx.capisco.modules.rulemanager.service.ValueListService;
import ai.octryx.capisco.modules.rulemanager.service.ValueListService.CreateListRequest;
import ai.octryx.capisco.modules.rulemanager.service.ValueListService.ReplaceValuesRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/rule-manager/lists")
public class ValueListController {

    private final ValueListService lists;

    public ValueListController(ValueListService lists) {
        this.lists = lists;
    }

    public record TestValueRequest(String value) {}

    public record DraftTestRequest(String matchMode, List<String> values, String value) {}

    @GetMapping
    public List<Map<String, Object>> list(@RequestParam(name = "tenantId", required = false) String tenantId,
                                          @RequestParam(name = "q", required = false) String search) {
        return lists.listVisible(tenantId, search);
    }

    @GetMapping("/search")
    public List<Map<String, Object>> search(@RequestParam(name = "tenantId", required = false) String tenantId,
                                            @RequestParam("q") String query) {
        return lists.fuzzySearch(tenantId, query);
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable("id") long id) {
        return lists.get(id);
    }

    @GetMapping("/{id}/usage")
    public Map<String, Object> usage(@PathVariable("id") long id) {
        return lists.usage(id);
    }

    @GetMapping("/{id}/entries")
    public List<Map<String, Object>> entries(@PathVariable("id") long id) {
        return lists.entriesOf(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@RequestBody CreateListRequest req) {
        return lists.create(req);
    }

    @PutMapping("/{id}")
    public Map<String, Object> replace(@PathVariable("id") long id, @RequestBody ReplaceValuesRequest req) {
        return lists.replaceValues(id, req);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") long id) {
        lists.delete(id);
    }

    @PostMapping("/{id}/test")
    public ListPatternMatcher.TestResult testStored(@PathVariable("id") long id,
                                                    @RequestBody TestValueRequest req) {
        return lists.testStoredList(id, req == null ? null : req.value());
    }

    @PostMapping("/test")
    public ListPatternMatcher.TestResult testDraft(@RequestBody DraftTestRequest req) {
        if (req == null) {
            return ListPatternMatcher.test(ListPatternMatcher.EXACT, List.of(), null);
        }
        return lists.testDraftValues(req.matchMode(), req.values(), req.value());
    }

    @GetMapping("/managed")
    public List<Map<String, Object>> managed(@RequestParam("tenantId") String tenantId) {
        return lists.availableManagedLists(tenantId);
    }
}
