package ai.octryx.capisco.modules.mail.parse;

import ai.octryx.capisco.moduleapi.messaging.InboundAttachment;
import ai.octryx.capisco.modules.mail.MailSettings;
import ai.octryx.capisco.modules.mail.store.Hashes;
import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeUtility;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Parses a raw message under limits: total size, number of parts, nesting depth and text length. Every header,
 * body and file is foreign data; the HTML is cleaned to basic formatting with no images or other external content.
 */
public final class MimeReader {

    private static final Session SESSION = Session.getInstance(new Properties());
    private static final List<String> SIGNALS = List.of("auto-submitted", "precedence", "list-id", "list-unsubscribe",
            "x-autoreply", "x-autorespond", "x-auto-response-suppress");

    private final MailSettings limits;

    public MimeReader(MailSettings limits) {
        this.limits = limits;
    }

    public ParsedMail read(byte[] raw) throws MimeLimitException {
        if (raw.length > limits.maxMessageBytes()) throw new MimeLimitException("The message is larger than allowed");
        try {
            MimeMessage message = new MimeMessage(SESSION, new ByteArrayInputStream(raw));
            Walk walk = new Walk();
            walk.visit(message, 0);
            Map<String, String> signals = new LinkedHashMap<>();
            for (String name : SIGNALS) {
                String value = message.getHeader(name, ",");
                if (value != null) signals.put(name, clip(value, 500));
            }
            InternetAddress from = firstAddress(message.getHeader("From", ","));
            String returnPath = message.getHeader("Return-Path", ",");
            DeliveryReport report = walk.statusBody == null ? null
                    : DeliveryStatusParser.parse(walk.statusBody, walk.originalMessageId);
            String text = walk.text.isEmpty() && walk.html != null ? Jsoup.parse(walk.html).wholeText() : walk.text.toString();
            return new ParsedMail(MessageIds.first(message.getHeader("Message-ID", ",")),
                    MessageIds.parse(message.getHeader("In-Reply-To", " ")),
                    MessageIds.parse(message.getHeader("References", " ")),
                    clip(decode(message.getHeader("Subject", " ")), 500),
                    from == null ? null : from.getAddress().toLowerCase(Locale.ROOT),
                    from == null ? null : clip(from.getPersonal(), 200),
                    addresses(message.getHeader("To", ",")), addresses(message.getHeader("Cc", ",")),
                    returnPath == null ? null : returnPath.strip(), signals, clip(text, limits.maxTextChars()),
                    walk.html == null ? null : clean(walk.html), walk.files, report, Hashes.sha256(raw));
        } catch (MimeLimitException e) {
            throw e;
        } catch (Exception e) {
            throw new MimeLimitException("The message cannot be read: " + e.getClass().getSimpleName());
        }
    }

    /** Basic formatting only: no images, scripts, styles, forms or frames; links get rel=nofollow. */
    static String clean(String html) {
        return Jsoup.clean(html, Safelist.basic());
    }

    /** Collects text, HTML, files and report parts depth first. */
    private final class Walk {
        final StringBuilder text = new StringBuilder();
        String html;
        String statusBody;
        String originalMessageId;
        final List<InboundAttachment> files = new ArrayList<>();
        int parts;
        long fileBytes;

        void visit(Part part, int depth) throws Exception {
            if (depth > limits.maxDepth()) throw new MimeLimitException("The message is nested too deeply");
            if (++parts > limits.maxParts()) throw new MimeLimitException("The message has too many parts");
            ContentType type = contentType(part);
            String base = type.getBaseType().toLowerCase(Locale.ROOT);
            if (base.startsWith("multipart/")) {
                Multipart multipart = (Multipart) part.getContent();
                for (int i = 0; i < multipart.getCount(); i++) {
                    BodyPart child = multipart.getBodyPart(i);
                    visit(child, depth + 1);
                }
                return;
            }
            if (base.equals("message/delivery-status")) {
                statusBody = read(part.getInputStream(), 256 * 1024);
                return;
            }
            if (statusBody != null || base.equals("text/rfc822-headers")) {
                if (base.equals("message/rfc822") || base.equals("text/rfc822-headers")) {
                    originalMessageId = originalId(part);
                    return;
                }
            }
            boolean attachment = Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition()) || part.getFileName() != null;
            if (!attachment && base.equals("text/plain") && text.isEmpty()) {
                text.append(clip(textOf(part), limits.maxTextChars()));
            } else if (!attachment && base.equals("text/html") && html == null) {
                html = clip(textOf(part), limits.maxTextChars() * 2);
            } else {
                file(part, base);
            }
        }

        private void file(Part part, String base) throws Exception {
            byte[] content = part.getInputStream().readAllBytes();
            fileBytes += content.length;
            if (fileBytes > limits.maxMessageBytes()) throw new MimeLimitException("The files are larger than allowed");
            String name = part.getFileName() == null ? null : decode(part.getFileName());
            String contentId = part instanceof jakarta.mail.internet.MimePart mime ? mime.getContentID() : null;
            files.add(new InboundAttachment(name == null ? "attachment" : name, base, contentId,
                    Part.INLINE.equalsIgnoreCase(part.getDisposition()), content));
        }

        /** The Message-ID of the returned original, from its headers only. */
        private String originalId(Part part) throws Exception {
            String head = read(part.getInputStream(), 64 * 1024);
            int end = head.indexOf("\n\n");
            if (end < 0) end = head.indexOf("\r\n\r\n");
            String headers = end < 0 ? head : head.substring(0, end);
            for (String line : headers.replace("\r\n", "\n").replaceAll("\n[ \t]+", " ").split("\n")) {
                if (line.toLowerCase(Locale.ROOT).startsWith("message-id:")) return MessageIds.first(line.substring(11));
            }
            return null;
        }
    }

    private static ContentType contentType(Part part) {
        try {
            return new ContentType(part.getContentType());
        } catch (Exception e) {
            try {
                return new ContentType("application/octet-stream");
            } catch (Exception impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    /** A text part in its declared charset; an unknown charset is read as UTF-8. */
    private static String textOf(Part part) throws Exception {
        try {
            Object content = part.getContent();
            if (content instanceof String s) return s;
        } catch (java.io.UnsupportedEncodingException e) {
            // falls back to UTF-8 below
        }
        return read(part.getInputStream(), Integer.MAX_VALUE - 16);
    }

    private static String read(InputStream in, int maxBytes) throws Exception {
        try (in) {
            byte[] bytes = in.readNBytes(maxBytes);
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static List<String> addresses(String header) {
        if (header == null) return List.of();
        try {
            return Arrays.stream(InternetAddress.parseHeader(header, false)).map(InternetAddress::getAddress)
                    .filter(Objects::nonNull).map(a -> a.toLowerCase(Locale.ROOT)).distinct().limit(100).toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    private static InternetAddress firstAddress(String header) {
        if (header == null) return null;
        try {
            InternetAddress[] found = InternetAddress.parseHeader(header, false);
            return found.length == 0 || found[0].getAddress() == null ? null : found[0];
        } catch (Exception e) {
            return null;
        }
    }

    private static String decode(String value) {
        if (value == null) return null;
        try {
            return MimeUtility.decodeText(MimeUtility.unfold(value));
        } catch (Exception e) {
            return value;
        }
    }

    private static String clip(String value, int max) {
        if (value == null) return null;
        return value.length() > max ? value.substring(0, max) : value;
    }
}
