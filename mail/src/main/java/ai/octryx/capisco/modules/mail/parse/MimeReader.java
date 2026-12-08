package ai.octryx.capisco.modules.mail.parse;

import ai.octryx.capisco.moduleapi.messaging.InboundAttachment;
import ai.octryx.capisco.modules.mail.MailSettings;
import ai.octryx.capisco.modules.mail.store.Hashes;
import jakarta.mail.Header;
import jakarta.mail.Session;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Parses a raw message under limits: total size, number of parts, nesting depth and text length. Every header,
 * body and file is foreign data; the HTML is cleaned to basic formatting with no images or other external content.
 */
public final class MimeReader {

    private static final Session SESSION = Session.getInstance(new Properties());
    private static final List<String> SIGNALS = List.of("auto-submitted", "precedence", "list-id", "list-unsubscribe",
            "list-post", "x-autoreply", "x-autorespond", "x-auto-response-suppress");
    private static final List<String> DELIVERED_TO = List.of("Delivered-To", "X-Original-To", "Envelope-To",
            "X-Envelope-To");
    private static final List<String> FINGERPRINTED = List.of("Message-ID", "From", "To", "Cc", "Subject", "Date");

    private final MailSettings limits;

    public MimeReader(MailSettings limits) {
        this.limits = limits;
    }

    public ParsedMail read(byte[] raw) throws MimeLimitException {
        if (raw.length > limits.maxMessageBytes()) {
            throw new MimeLimitException(MimeLimitException.Kind.OVERSIZED, "The message is larger than allowed");
        }
        MimeMessage message = open(raw);
        MimeWalk walk = new MimeWalk(limits);
        try {
            walk.visit(message, 0);
        } catch (MimeLimitException e) {
            throw e;
        } catch (Exception e) {
            throw new MimeLimitException(MimeLimitException.Kind.BROKEN,
                    "The message structure cannot be read: " + e.getClass().getSimpleName());
        }
        DeliveryReport report = walk.statusBody == null ? null
                : DeliveryStatusParser.parse(walk.statusBody, walk.originalMessageId);
        String text = walk.text.isEmpty() && walk.html != null ? Jsoup.parse(walk.html).wholeText() : walk.text.toString();
        ParsedMail mail = assemble(message, raw, TextDecoding.withoutControls(text),
                walk.html == null ? null : clean(walk.html), walk.files, report, walk.problems);
        if (mail.fromAddress() == null) {
            throw new MimeLimitException(MimeLimitException.Kind.BROKEN, "The message has no readable sender address");
        }
        return mail;
    }

    /** Headers and the raw body as plain text, without files: for a broken message a person chose to release. */
    public ParsedMail readDegraded(byte[] raw) throws MimeLimitException {
        MimeMessage message = open(raw);
        int start = bodyStart(raw);
        int length = Math.min(raw.length - start, limits.maxTextChars() * 4);
        byte[] body = Arrays.copyOfRange(raw, start, start + Math.max(0, length));
        String text = TextDecoding.decode(body, TextDecoding.charsetOf(header(message, "Content-Type")));
        if (text.length() > limits.maxTextChars()) text = text.substring(0, limits.maxTextChars());
        return assemble(message, raw, text, null, List.of(), null,
                List.of("Read as plain text because the structure could not be used"));
    }

    /** Basic formatting only: no images, scripts, styles, forms or frames; links get rel=nofollow. */
    static String clean(String html) {
        return Jsoup.clean(html, Safelist.basic());
    }

    private static MimeMessage open(byte[] raw) throws MimeLimitException {
        try {
            return new MimeMessage(SESSION, new ByteArrayInputStream(raw));
        } catch (Exception e) {
            throw new MimeLimitException(MimeLimitException.Kind.BROKEN, "The message headers cannot be read");
        }
    }

    private ParsedMail assemble(MimeMessage message, byte[] raw, String text, String html,
                                List<InboundAttachment> files, DeliveryReport report, List<String> problems) {
        Map<String, String> signals = new LinkedHashMap<>();
        for (String name : SIGNALS) {
            String value = header(message, name);
            if (value != null) signals.put(name, clip(HeaderText.decode(value), 500));
        }
        String reportType = reportType(header(message, "Content-Type"));
        if (reportType != null) signals.put("report-type", reportType);
        String rawFrom = HeaderText.repair(HeaderText.unfold(header(message, "From")));
        InternetAddress from = firstAddress(rawFrom);
        String returnPath = header(message, "Return-Path");
        String messageId = MessageIds.first(header(message, "Message-ID"));
        return new ParsedMail(messageId, MessageIds.parse(header(message, "In-Reply-To")),
                MessageIds.parse(header(message, "References")), clip(HeaderText.decode(header(message, "Subject")), 500),
                from == null ? null : from.getAddress().toLowerCase(Locale.ROOT),
                from == null ? null : clip(displayName(rawFrom), 200), addresses(header(message, "To")),
                addresses(header(message, "Cc")), returnPath == null ? null : returnPath.strip(), signals,
                clip(text, limits.maxTextChars()), html, files, report, Hashes.sha256(raw),
                trace(message, raw, problems));
    }

    private MailTrace trace(MimeMessage message, byte[] raw, List<String> problems) {
        List<String> deliveredTo = new ArrayList<>();
        for (String name : DELIVERED_TO) deliveredTo.addAll(addresses(header(message, name)));
        Map<String, String> headers = new LinkedHashMap<>();
        List<String> authentication = new ArrayList<>();
        int hops = 0;
        try {
            Enumeration<Header> all = message.getAllHeaders();
            while (all.hasMoreElements()) {
                Header h = all.nextElement();
                String name = h.getName().toLowerCase(Locale.ROOT);
                if (name.equals("received")) hops++;
                if (name.equals("authentication-results") && authentication.size() < 10) {
                    authentication.add(clip(HeaderText.decode(h.getValue()), 1000));
                }
                if (headers.size() < 200) headers.putIfAbsent(name, clip(HeaderText.decode(h.getValue()), 1000));
            }
        } catch (Exception e) {
            // headers that cannot be listed leave the trace partial
        }
        return new MailTrace(deliveredTo.stream().distinct().limit(20).toList(), hops, authentication, headers,
                fingerprint(message, raw), problems);
    }

    /** The message without the trace headers that relays add: chosen headers plus the body bytes. */
    private static String fingerprint(MimeMessage message, byte[] raw) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String name : FINGERPRINTED) {
            String value = header(message, name);
            out.writeBytes((name + ":" + (value == null ? "" : HeaderText.unfold(value).strip()) + "\n")
                    .getBytes(StandardCharsets.UTF_8));
        }
        int start = bodyStart(raw);
        out.write(raw, start, raw.length - start);
        return Hashes.sha256(out.toByteArray());
    }

    private static int bodyStart(byte[] raw) {
        for (int i = 0; i + 1 < raw.length; i++) {
            if (raw[i] == '\n' && raw[i + 1] == '\n') return i + 2;
            if (raw[i] == '\n' && raw[i + 1] == '\r' && i + 2 < raw.length && raw[i + 2] == '\n') return i + 3;
        }
        return raw.length;
    }

    private static String header(MimeMessage message, String name) {
        try {
            return message.getHeader(name, ",");
        } catch (Exception e) {
            return null;
        }
    }

    private static String reportType(String contentType) {
        if (contentType == null) return null;
        try {
            ContentType type = new ContentType(contentType);
            return type.match("multipart/report") ? type.getParameter("report-type") : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** The display name before the address, or a trailing comment, decoded. */
    static String displayName(String rawFrom) {
        if (rawFrom == null) return null;
        String name = null;
        int angle = rawFrom.lastIndexOf('<');
        if (angle > 0) {
            name = rawFrom.substring(0, angle).strip();
        } else if (rawFrom.indexOf('(') >= 0 && rawFrom.lastIndexOf(')') > rawFrom.indexOf('(')) {
            name = rawFrom.substring(rawFrom.indexOf('(') + 1, rawFrom.lastIndexOf(')'));
        }
        if (name == null) return null;
        if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\"")) {
            name = name.substring(1, name.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
        }
        String decoded = HeaderText.decode(name);
        return decoded == null || decoded.isBlank() ? null : decoded;
    }

    private static List<String> addresses(String header) {
        if (header == null) return List.of();
        try {
            return Arrays.stream(InternetAddress.parseHeader(HeaderText.repair(HeaderText.unfold(header)), false))
                    .map(InternetAddress::getAddress).filter(Objects::nonNull).map(a -> a.toLowerCase(Locale.ROOT))
                    .distinct().limit(100).toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    private static InternetAddress firstAddress(String header) {
        if (header == null) return null;
        try {
            InternetAddress[] found = InternetAddress.parseHeader(header, false);
            return found.length == 0 || found[0].getAddress() == null || !found[0].getAddress().contains("@") ? null
                    : found[0];
        } catch (Exception e) {
            return null;
        }
    }

    private static String clip(String value, int max) {
        if (value == null) return null;
        return value.length() > max ? value.substring(0, max) : value;
    }
}
