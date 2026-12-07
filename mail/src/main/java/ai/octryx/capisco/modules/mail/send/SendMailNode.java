package ai.octryx.capisco.modules.mail.send;

import ai.octryx.capisco.moduleapi.messaging.SettingField;
import ai.octryx.capisco.moduleapi.workflow.NodeCall;
import ai.octryx.capisco.moduleapi.workflow.WorkflowNodeType;
import ai.octryx.capisco.modules.mail.MailModule;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Workflow node "Send mail" ({@code mail.send}): answers a conversation with a text template, an identity of the
 * workflow's workspace, a signature, recipients and attached files. Run variables are filled in by the host.
 */
public final class SendMailNode implements WorkflowNodeType {

    private final MailModule module;

    public SendMailNode(MailModule module) {
        this.module = module;
    }

    @Override public String id() { return "mail.send"; }

    @Override public String label() { return "mail.node.send"; }

    @Override public String description() { return "mail.node.send.description"; }

    @Override
    public List<SettingField> settings() {
        return List.of(
                new SettingField("conversation", "mail.node.conversation", SettingField.Type.TEXT, true, List.of(),
                        "${input.conversation}", "mail.node.conversation.help"),
                SettingField.text("identity", "mail.node.identity", true),
                new SettingField("signature", "mail.node.signature", SettingField.Type.TEXT, false, List.of(), "auto",
                        "mail.node.signature.help"),
                new SettingField("layout", "mail.node.layout", SettingField.Type.TEXT, false, List.of(), "auto",
                        "mail.node.layout.help"),
                SettingField.select("format", "mail.node.format", List.of(
                        SettingField.option("html+text", "HTML + text"), SettingField.option("text", "Text only")), "html+text"),
                new SettingField("to", "mail.node.to", SettingField.Type.TEXT, false, List.of(), null, "mail.node.to.help"),
                SettingField.text("cc", "mail.node.cc", false),
                new SettingField("subject", "mail.node.subject", SettingField.Type.TEXT, false, List.of(), null,
                        "mail.node.subject.help"),
                new SettingField("text", "mail.node.text", SettingField.Type.MULTILINE, true, List.of(), null,
                        "mail.node.text.help"),
                new SettingField("attachments", "mail.node.attachments", SettingField.Type.TEXT, false, List.of(), null,
                        "mail.node.attachments.help"),
                new SettingField("automatic", "mail.node.automatic", SettingField.Type.BOOLEAN, false, List.of(), "true",
                        "mail.node.automatic.help"),
                SettingField.text("parentEntryId", "mail.node.parent", false));
    }

    @Override
    public Map<String, Object> execute(NodeCall call) {
        try {
            return module.composer().send(new SendRequest(call.workspaceId(), call.text("identity").strip(),
                    call.text("conversation").strip(), list(call.settings().get("to")), list(call.settings().get("cc")),
                    call.text("subject"), call.text("text"), call.text("signature").strip(),
                    list(call.settings().get("attachments")), !"false".equalsIgnoreCase(call.text("automatic").strip()),
                    call.text("parentEntryId"), call.username(), call.text("layout").strip(), call.text("format").strip()));
        } catch (RuntimeException e) {
            return Map.of("success", false, "error", String.valueOf(e.getMessage()));
        }
    }

    static List<String> list(Object value) {
        if (value == null) return List.of();
        if (value instanceof List<?> items) return items.stream().map(String::valueOf).map(String::strip)
                .filter(s -> !s.isEmpty()).toList();
        return Arrays.stream(String.valueOf(value).split("[,;\\s]+")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }
}
