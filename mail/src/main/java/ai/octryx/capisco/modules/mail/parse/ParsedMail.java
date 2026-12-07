package ai.octryx.capisco.modules.mail.parse;

import ai.octryx.capisco.moduleapi.messaging.InboundAttachment;

import java.util.List;
import java.util.Map;

/**
 * A received message after parsing under limits: ids exactly as sent, addresses, the text, the cleaned HTML, files,
 * the headers that matter for classification, a delivery report when the message is one, and its trace.
 */
public record ParsedMail(String messageId, List<String> inReplyTo, List<String> references, String subject,
                         String fromAddress, String fromName, List<String> to, List<String> cc, String returnPath,
                         Map<String, String> signals, String bodyText, String bodyHtml,
                         List<InboundAttachment> attachments, DeliveryReport deliveryReport, String sha256,
                         MailTrace trace) {

    public ParsedMail {
        inReplyTo = List.copyOf(inReplyTo);
        references = List.copyOf(references);
        to = List.copyOf(to);
        cc = List.copyOf(cc);
        signals = Map.copyOf(signals);
        attachments = List.copyOf(attachments);
        trace = trace == null ? MailTrace.of(sha256) : trace;
    }

    /** A message without trace facts; its fingerprint is the content hash. */
    public ParsedMail(String messageId, List<String> inReplyTo, List<String> references, String subject,
                      String fromAddress, String fromName, List<String> to, List<String> cc, String returnPath,
                      Map<String, String> signals, String bodyText, String bodyHtml,
                      List<InboundAttachment> attachments, DeliveryReport deliveryReport, String sha256) {
        this(messageId, inReplyTo, references, subject, fromAddress, fromName, to, cc, returnPath, signals, bodyText,
                bodyHtml, attachments, deliveryReport, sha256, null);
    }

    /** The same message without its files, e.g. released from quarantine with the files withheld. */
    public ParsedMail withoutAttachments() {
        return new ParsedMail(messageId, inReplyTo, references, subject, fromAddress, fromName, to, cc, returnPath,
                signals, bodyText, bodyHtml, List.of(), deliveryReport, sha256, trace);
    }

    /** The ids this message answers, oldest first: References, then In-Reply-To when not already listed. */
    public List<String> answeredIds() {
        java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>(references);
        ids.addAll(inReplyTo);
        return List.copyOf(ids);
    }

    public String signal(String header) {
        return signals.get(header);
    }
}
