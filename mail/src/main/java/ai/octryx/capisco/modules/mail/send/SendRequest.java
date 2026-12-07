package ai.octryx.capisco.modules.mail.send;

import java.util.List;

/**
 * An outgoing mail as a workflow asks for it. {@code callerWorkspaceId} is the workflow's workspace (null for a
 * Global workflow); {@code automatic} marks mail no person wrote, which carries Auto-Submitted and is throttled.
 */
public record SendRequest(Long callerWorkspaceId, String identityId, String conversation, List<String> to,
                          List<String> cc, String subject, String text, String signature, List<String> attachments,
                          boolean automatic, String parentEntryId, String username, String layout, String format) {

    public SendRequest {
        to = to == null ? List.of() : List.copyOf(to);
        cc = cc == null ? List.of() : List.copyOf(cc);
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }
}
