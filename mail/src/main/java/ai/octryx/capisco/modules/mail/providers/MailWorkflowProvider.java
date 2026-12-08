package ai.octryx.capisco.modules.mail.providers;

import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.moduleapi.workflow.WorkflowExtensionProvider;
import ai.octryx.capisco.moduleapi.workflow.WorkflowNodeType;
import ai.octryx.capisco.moduleapi.workflow.WorkflowTriggerType;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.intake.MailPlacement;
import ai.octryx.capisco.modules.mail.send.SendMailNode;
import ai.octryx.capisco.modules.mail.send.BeforeSend;

import java.util.List;

/** Contributes the trigger "Mail received" and the node "Send mail". */
public final class MailWorkflowProvider implements WorkflowExtensionProvider {

    @Override
    public List<WorkflowTriggerType> triggerTypes(MessagingHost host) {
        return List.of(new WorkflowTriggerType(MailPlacement.TRIGGER, "mail.trigger.received",
                "mail.trigger.received.description", List.of("conversation", "entryId", "from", "fromName", "subject",
                "messageId", "newConversation", "attachments")),
                new WorkflowTriggerType(BeforeSend.TRIGGER, "mail.trigger.beforeSend", "mail.trigger.beforeSend.description",
                        List.of("conversation", "identity", "subject", "recipients", "message"), true));
    }

    @Override
    public List<WorkflowNodeType> nodeTypes(MessagingHost host) {
        return List.of(new SendMailNode(MailModule.of(host)));
    }
}
