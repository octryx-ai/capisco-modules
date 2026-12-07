package ai.octryx.capisco.modules.mail.send;

import ai.octryx.capisco.moduleapi.messaging.ConversationGateway;
import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.moduleapi.messaging.OutboxGateway;
import ai.octryx.capisco.moduleapi.messaging.TriggerGateway;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class BeforeSendTest {

    private static MessagingHost host(Supplier<List<Map<String, Object>>> hook) {
        TriggerGateway triggers = new TriggerGateway() {
            @Override
            public int fire(String type, long accountId, Map<String, Object> payload, String key) {
                return 0;
            }

            @Override
            public List<Map<String, Object>> runWorkspaceHook(String type, long workspace, Map<String, Object> input,
                                                              Duration timeout) {
                return hook.get();
            }
        };
        return new MessagingHost() {
            @Override public ConversationGateway conversations() { return null; }
            @Override public OutboxGateway outbox() { return null; }
            @Override public TriggerGateway triggers() { return triggers; }
            @Override public Optional<String> setting(String name) { return Optional.empty(); }
        };
    }

    @Test
    void aWorkflowAppendsAndPrependsBlocks() {
        var hook = new BeforeSend(host(() -> List.of(Map.of("response", Map.of(
                "prepend", List.of(Map.of("format", "text", "content", "Ticket INC-1")),
                "append", List.of(Map.of("format", "markdown", "content", "Rate us: **[survey](https://example.test/s)**")),
                "variables", Map.of("survey", "https://example.test/s"))))));
        var changes = hook.run(4, Map.of("conversation", "C-1"));
        assertEquals(1, changes.prepend().size());
        assertEquals(1, changes.append().size());
        assertEquals("https://example.test/s", changes.variables().get("hook.survey"));
        String html = changes.html("<p>Hello</p>");
        assertTrue(html.indexOf("Ticket INC-1") < html.indexOf("Hello"));
        assertTrue(html.contains("<strong>") && html.contains("https://example.test/s"), html);
    }

    @Test
    void aFailingOrSlowHookLeavesTheMailUnchanged() {
        var failing = new BeforeSend(host(() -> { throw new IllegalStateException("Workspace hook timed out"); }));
        var changes = failing.run(4, Map.of());
        assertTrue(changes.prepend().isEmpty());
        assertTrue(changes.append().isEmpty());
        assertEquals("<p>Hello</p>", changes.html("<p>Hello</p>"));
    }

    @Test
    void anInvalidResponseIsIgnoredAsAWhole() {
        var invalid = new BeforeSend(host(() -> List.of(Map.of("response", Map.of(
                "append", List.of(Map.of("format", "html", "content", "<script>alert(1)</script>")))))));
        assertTrue(invalid.run(4, Map.of()).append().isEmpty());
    }

    @Test
    void textBlocksAreEscaped() {
        var hook = new BeforeSend(host(() -> List.of(Map.of("response", Map.of(
                "append", List.of(Map.of("format", "text", "content", "<b>not bold</b>")))))));
        String html = hook.run(4, Map.of()).html("");
        assertFalse(html.contains("<b>"), html);
        assertTrue(html.contains("&lt;b&gt;"), html);
    }
}
