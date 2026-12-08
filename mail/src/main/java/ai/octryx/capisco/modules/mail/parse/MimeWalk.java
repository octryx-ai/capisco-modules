package ai.octryx.capisco.modules.mail.parse;

import ai.octryx.capisco.moduleapi.messaging.InboundAttachment;
import ai.octryx.capisco.modules.mail.MailSettings;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimePart;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Walks the parts of a message depth first under the parser's limits and collects text, HTML, files and report
 * parts. A damaged leaf (unknown transfer encoding, bad type) is read leniently or left out with a noted problem.
 */
final class MimeWalk {

    private static final Pattern BASE_TYPE = Pattern.compile("^\\s*([A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+)");

    private final MailSettings limits;
    final StringBuilder text = new StringBuilder();
    final List<InboundAttachment> files = new ArrayList<>();
    final List<String> problems = new ArrayList<>();
    String html;
    String statusBody;
    String originalMessageId;
    private int parts;
    private long fileBytes;

    MimeWalk(MailSettings limits) {
        this.limits = limits;
    }

    void visit(Part part, int depth) throws Exception {
        if (depth > limits.maxDepth()) throw over("The message is nested too deeply");
        if (++parts > limits.maxParts()) throw over("The message has too many parts");
        String rawType = part.getContentType();
        String base = baseType(rawType);
        if (base.startsWith("multipart/")) {
            if (!(part.getContent() instanceof Multipart multipart)) {
                throw new MimeLimitException(MimeLimitException.Kind.BROKEN, "A multipart part has no parts");
            }
            for (int i = 0; i < multipart.getCount(); i++) visit(multipart.getBodyPart(i), depth + 1);
            return;
        }
        if (base.equals("message/delivery-status")) {
            statusBody = read(part.getInputStream(), 256 * 1024);
            return;
        }
        if ((statusBody != null && base.equals("message/rfc822")) || base.equals("text/rfc822-headers")) {
            originalMessageId = originalId(part);
            return;
        }
        String name = fileName(part);
        boolean attachment = name != null || Part.ATTACHMENT.equalsIgnoreCase(disposition(part));
        if (!attachment && base.equals("text/plain") && text.isEmpty()) {
            text.append(clip(textOf(part, rawType), limits.maxTextChars()));
        } else if (!attachment && base.equals("text/html") && html == null) {
            html = clip(textOf(part, rawType), limits.maxTextChars() * 2);
        } else {
            file(part, base, name);
        }
    }

    /** The base type; an unparsable value keeps its leading type when one is there, else it counts as a file. */
    static String baseType(String rawType) {
        if (rawType == null) return "text/plain";
        try {
            return new ContentType(rawType).getBaseType().toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            Matcher m = BASE_TYPE.matcher(rawType);
            return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : "application/octet-stream";
        }
    }

    private MimeLimitException over(String reason) {
        return new MimeLimitException(MimeLimitException.Kind.OVERSIZED, reason);
    }

    private String textOf(Part part, String rawType) throws Exception {
        int max = limits.maxTextChars() * 4;
        byte[] bytes;
        try (InputStream in = part.getInputStream()) {
            bytes = in.readNBytes(max);
        } catch (Exception e) {
            problems.add("A text part could not be decoded and is shown as sent");
            try (InputStream in = rawStream(part)) {
                bytes = in.readNBytes(max);
            }
        }
        return TextDecoding.decode(bytes, TextDecoding.charsetOf(rawType));
    }

    /** The part's bytes before transfer decoding. */
    private static InputStream rawStream(Part part) throws Exception {
        if (part instanceof MimeBodyPart body) return body.getRawInputStream();
        if (part instanceof MimeMessage message) return message.getRawInputStream();
        return part.getInputStream();
    }

    private void file(Part part, String base, String name) throws Exception {
        String label = name == null ? "attachment" : name;
        byte[] content;
        try (InputStream in = part.getInputStream()) {
            content = in.readAllBytes();
        } catch (Exception e) {
            problems.add("The file " + label + " could not be decoded and was left out");
            return;
        }
        fileBytes += content.length;
        if (fileBytes > limits.maxMessageBytes()) throw over("The files are larger than allowed");
        String contentId = part instanceof MimePart mime ? safe(mime::getContentID) : null;
        files.add(new InboundAttachment(label, base, contentId, Part.INLINE.equalsIgnoreCase(disposition(part)), content));
    }

    private static String fileName(Part part) {
        String name = safe(part::getFileName);
        return name == null || name.isBlank() ? null : HeaderText.decode(name);
    }

    private static String disposition(Part part) {
        return safe(part::getDisposition);
    }

    /** The Message-ID of the returned original, from its headers only. */
    private static String originalId(Part part) throws Exception {
        String head = read(part.getInputStream(), 64 * 1024);
        int end = head.indexOf("\n\n");
        if (end < 0) end = head.indexOf("\r\n\r\n");
        String headers = end < 0 ? head : head.substring(0, end);
        for (String line : headers.replace("\r\n", "\n").replaceAll("\n[ \t]+", " ").split("\n")) {
            if (line.toLowerCase(Locale.ROOT).startsWith("message-id:")) return MessageIds.first(line.substring(11));
        }
        return null;
    }

    private static String read(InputStream in, int maxBytes) throws Exception {
        try (in) {
            return new String(in.readNBytes(maxBytes), StandardCharsets.UTF_8);
        }
    }

    private static String clip(String value, int max) {
        return value.length() > max ? value.substring(0, max) : value;
    }

    private interface Lookup {
        String get() throws Exception;
    }

    private static String safe(Lookup lookup) {
        try {
            return lookup.get();
        } catch (Exception e) {
            return null;
        }
    }
}
