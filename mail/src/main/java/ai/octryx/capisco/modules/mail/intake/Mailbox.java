package ai.octryx.capisco.modules.mail.intake;

import ai.octryx.capisco.modules.mail.thread.MailboxPolicy;

/** An inbound account as intake sees it: its id, tenant, workspace and what it accepts. */
public record Mailbox(long accountId, Long tenantId, Long workspaceId, MailboxPolicy policy) {
}
