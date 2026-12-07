package ai.octryx.capisco.modules.mail.send;

import ai.octryx.capisco.moduleapi.messaging.FileContent;
import ai.octryx.capisco.modules.mail.config.MailIdentity;
import ai.octryx.capisco.modules.mail.html.MailBodyRenderer;
import jakarta.activation.DataHandler;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.*;
import jakarta.mail.util.ByteArrayDataSource;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;

/**
 * Builds the MIME message of a queued mail: From and Reply-To of the identity, the fixed Message-ID, In-Reply-To
 * and References, Auto-Submitted for automatic mail (RFC 3834), the text, optional HTML and the attached files.
 */
public final class MimeComposer {

    /** What goes into one message. */
    public record Draft(MailIdentity identity, String messageId, List<String> to, List<String> cc, String subject,
                       String text, String html, String inReplyTo, List<String> references, boolean automatic,
                       List<FileContent> files, FileContent inlineLogo) {
        public Draft(MailIdentity identity, String messageId, List<String> to, List<String> cc, String subject,
                     String text, String html, String inReplyTo, List<String> references, boolean automatic,
                     List<FileContent> files) {
            this(identity, messageId, to, cc, subject, text, html, inReplyTo, references, automatic, files, null);
        }
    }

    private MimeComposer() {
    }

    public static MimeMessage compose(Session session, Draft draft) throws MessagingException {
        MimeMessage message = new FixedIdMessage(session, draft.messageId());
        MailIdentity identity = draft.identity();
        message.setFrom(address(identity.fromAddress(), identity.fromName()));
        if (identity.replyTo() != null) message.setReplyTo(new InternetAddress[]{address(identity.replyTo(), identity.fromName())});
        if (!draft.to().isEmpty()) message.setRecipients(Message.RecipientType.TO, join(draft.to()));
        if (!draft.cc().isEmpty()) message.setRecipients(Message.RecipientType.CC, join(draft.cc()));
        message.setSubject(clean(draft.subject()), StandardCharsets.UTF_8.name());
        message.setSentDate(new Date());
        if (draft.inReplyTo() != null) message.setHeader("In-Reply-To", draft.inReplyTo());
        if (!draft.references().isEmpty()) {
            message.setHeader("References", MimeUtility.fold(12, String.join(" ", draft.references())));
        }
        if (draft.automatic()) {
            message.setHeader("Auto-Submitted", draft.inReplyTo() != null ? "auto-replied" : "auto-generated");
            message.setHeader("X-Auto-Response-Suppress", "All");
        }
        MimeMultipart alternative = alternative(draft.text(), draft.html(), draft.inlineLogo());
        if (draft.files().isEmpty()) {
            if (alternative != null) message.setContent(alternative);
            else message.setText(draft.text() == null ? "" : draft.text(), StandardCharsets.UTF_8.name());
        } else {
            MimeMultipart mixed = new MimeMultipart("mixed");
            MimeBodyPart body = new MimeBodyPart();
            if (alternative != null) body.setContent(alternative);
            else body.setText(draft.text() == null ? "" : draft.text(), StandardCharsets.UTF_8.name());
            mixed.addBodyPart(body);
            for (FileContent file : draft.files()) {
                mixed.addBodyPart(filePart(file, MimeBodyPart.ATTACHMENT));
            }
            message.setContent(mixed);
        }
        message.saveChanges();
        return message;
    }

    /** Text and HTML as alternatives; null when there is only text. */
    private static MimeMultipart alternative(String text, String html, FileContent logo) throws MessagingException {
        if (html == null || html.isBlank()) return null;
        MimeMultipart alternative = new MimeMultipart("alternative");
        MimeBodyPart plain = new MimeBodyPart();
        plain.setText(text == null ? "" : text, StandardCharsets.UTF_8.name());
        MimeBodyPart rich = new MimeBodyPart();
        rich.setContent(html, "text/html; charset=UTF-8");
        alternative.addBodyPart(plain);
        if (logo == null) {
            alternative.addBodyPart(rich);
        } else {
            MimeMultipart related = new MimeMultipart("related");
            related.addBodyPart(rich);
            MimeBodyPart image = filePart(logo, MimeBodyPart.INLINE);
            image.setContentID("<" + MailBodyRenderer.LOGO_CID + ">");
            related.addBodyPart(image);
            MimeBodyPart inlineHtml = new MimeBodyPart();
            inlineHtml.setContent(related);
            alternative.addBodyPart(inlineHtml);
        }
        return alternative;
    }

    private static MimeBodyPart filePart(FileContent file, String disposition) throws MessagingException {
        MimeBodyPart part = new MimeBodyPart();
        String type = file.mediaType() == null ? "application/octet-stream" : file.mediaType();
        part.setDataHandler(new DataHandler(new ByteArrayDataSource(file.content(), type)));
        try {
            part.setFileName(MimeUtility.encodeText(file.filename(), "UTF-8", null));
        } catch (UnsupportedEncodingException e) {
            part.setFileName("attachment");
        }
        part.setDisposition(disposition);
        return part;
    }

    private static InternetAddress address(String email, String name) throws MessagingException {
        try {
            return name == null ? new InternetAddress(email, true) : new InternetAddress(email, clean(name), "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new MessagingException("Invalid sender name");
        }
    }

    private static String join(List<String> addresses) {
        return String.join(", ", addresses);
    }

    /** Header text without line breaks, so a value can never start another header. */
    static String clean(String value) {
        return value == null ? "" : value.replaceAll("[\\r\\n\\u0000]+", " ").strip();
    }

    /** Keeps the Message-ID chosen when the mail was queued, over every send attempt. */
    static final class FixedIdMessage extends MimeMessage {
        private final String id;

        FixedIdMessage(Session session, String id) {
            super(session);
            this.id = id;
        }

        @Override
        protected void updateMessageID() throws MessagingException {
            setHeader("Message-ID", id);
        }
    }
}
