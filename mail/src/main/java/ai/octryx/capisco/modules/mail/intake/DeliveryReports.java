package ai.octryx.capisco.modules.mail.intake;

import ai.octryx.capisco.moduleapi.messaging.ConversationGateway;
import ai.octryx.capisco.modules.mail.parse.DeliveryReport;
import ai.octryx.capisco.modules.mail.store.Diagnostics;
import ai.octryx.capisco.modules.mail.store.MessageIndex;
import ai.octryx.capisco.modules.mail.store.Values;

import java.time.Clock;
import java.util.*;

/**
 * Maps a delivery report (RFC 3464) to the sent message it names and records each recipient's fate there and as an
 * internal event of the conversation. A report that matches no sent message or recipient goes to review.
 */
public final class DeliveryReports {

    /** What became of a report: matched to a sent message, or not. */
    public record Outcome(boolean matched, String reference, String detail) {
    }

    private final ConversationGateway conversations;
    private final MessageIndex index;
    private final Diagnostics diagnostics;
    private final Clock clock;

    public DeliveryReports(ConversationGateway conversations, MessageIndex index, Diagnostics diagnostics, Clock clock) {
        this.conversations = conversations;
        this.index = index;
        this.diagnostics = diagnostics;
        this.clock = clock;
    }

    public Outcome handle(Mailbox mailbox, DeliveryReport report) {
        String original = report.originalMessageId();
        var sent = original == null ? Optional.<ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord>empty()
                : index.sent(original);
        if (sent.isEmpty()) {
            diagnostics.record(Diagnostics.Kind.REPORT, mailbox.accountId(), null, original, "unmatched",
                    "no sent message with this id");
            return new Outcome(false, null, "delivery report for an unknown message");
        }
        var data = new LinkedHashMap<>(sent.get().data());
        List<String> recipients = Values.strings(data, "recipients");
        String reference = Values.text(data, "reference");
        Map<String, Object> reports = new LinkedHashMap<>();
        if (data.get("reports") instanceof Map<?, ?> earlier) earlier.forEach((k, v) -> reports.put(String.valueOf(k), v));
        List<String> lines = new ArrayList<>();
        int matched = 0;
        for (DeliveryReport.Recipient r : report.recipients()) {
            if (!recipients.contains(r.address())) continue;
            matched++;
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("action", r.action());
            line.put("status", r.status());
            line.put("diagnostic", r.diagnostic());
            line.put("at", clock.instant().toString());
            reports.put(r.address(), line);
            lines.add(r.address() + ": " + r.action() + (r.status() == null ? "" : " " + r.status())
                    + (r.diagnostic() == null ? "" : " (" + r.diagnostic() + ")"));
        }
        if (matched == 0) {
            diagnostics.record(Diagnostics.Kind.REPORT, mailbox.accountId(), null, original, "unmatched",
                    "no reported recipient was a recipient of the sent message");
            return new Outcome(false, reference, "delivery report names no recipient of the sent message");
        }
        data.put("reports", reports);
        index.putSent(original, sent.get().tenantId(), "REPORTED", data);
        String text = "Delivery report for " + original + ": " + String.join("; ", lines);
        try {
            conversations.recordEvent(mailbox.accountId(), reference, "mail.delivery-report", text);
        } catch (RuntimeException e) {
            diagnostics.record(Diagnostics.Kind.REPORT, mailbox.accountId(), null, original, "outside mailbox",
                    "the sent message belongs to a conversation this mailbox cannot reach");
            return new Outcome(false, reference, "the sent message is outside this mailbox");
        }
        diagnostics.record(Diagnostics.Kind.REPORT, mailbox.accountId(), null, original, "matched", String.join("; ", lines));
        return new Outcome(true, reference, String.join("; ", lines));
    }
}
