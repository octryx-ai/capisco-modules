package ai.octryx.capisco.modules.mail.parse;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Header text as people wrote it: folding removed, raw 8-bit bytes read as UTF-8 (or Windows-1252), and encoded words
 * (RFC 2047) decoded, joining neighbours of one charset first so a character split over two words survives.
 */
public final class HeaderText {

    private static final Pattern WORD = Pattern.compile("=\\?([^?\\s]{1,60})\\?([BbQq])\\?([^?\\s]*)\\?=");
    private static final Pattern FOLD = Pattern.compile("\\r?\\n(?=[ \\t])");

    private HeaderText() {
    }

    /** Unstructured text such as a subject or a name: decoded, with runs of white space made one space. */
    public static String decode(String raw) {
        if (raw == null) return null;
        String text = words(repair(unfold(raw)));
        return TextDecoding.withoutControls(text.replaceAll("[\\t\\r\\n ]+", " ")).strip();
    }

    /** Removes folding line breaks and keeps the white space after them. */
    public static String unfold(String raw) {
        return raw == null ? null : FOLD.matcher(raw).replaceAll("");
    }

    /** Headers arrive byte for byte as Latin-1 characters; raw UTF-8 bytes among them are put back together. */
    public static String repair(String value) {
        if (value == null) return null;
        boolean high = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c > 0xFF) return value;
            if (c >= 0x80) high = true;
        }
        return high ? TextDecoding.guess(value.getBytes(StandardCharsets.ISO_8859_1)) : value;
    }

    private static String words(String text) {
        Matcher m = WORD.matcher(text);
        StringBuilder out = new StringBuilder();
        ByteArrayOutputStream pending = new ByteArrayOutputStream();
        String charset = null;
        int position = 0;
        boolean afterWord = false;
        while (m.find()) {
            String between = text.substring(position, m.start());
            if (!(afterWord && between.isBlank())) {
                flush(out, pending, charset);
                charset = null;
                out.append(between);
            }
            String wordCharset = m.group(1).contains("*") ? m.group(1).substring(0, m.group(1).indexOf('*')) : m.group(1);
            byte[] bytes = bytes(m.group(2), m.group(3));
            if (bytes == null) {
                flush(out, pending, charset);
                charset = null;
                out.append(m.group());
            } else {
                if (charset != null && !charset.equalsIgnoreCase(wordCharset)) flush(out, pending, charset);
                charset = wordCharset;
                pending.writeBytes(bytes);
            }
            position = m.end();
            afterWord = true;
        }
        flush(out, pending, charset);
        out.append(text.substring(position));
        return out.toString();
    }

    private static void flush(StringBuilder out, ByteArrayOutputStream pending, String charset) {
        if (pending.size() == 0) return;
        out.append(TextDecoding.decode(pending.toByteArray(), charset));
        pending.reset();
    }

    /** The bytes of one encoded word; null when it is malformed. */
    private static byte[] bytes(String encoding, String text) {
        try {
            if (encoding.equalsIgnoreCase("B")) {
                String padded = text + "===".substring(0, (4 - text.length() % 4) % 4);
                return Base64.getMimeDecoder().decode(padded);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '_') {
                    out.write(' ');
                } else if (c == '=' && i + 2 < text.length()) {
                    out.write(Integer.parseInt(text.substring(i + 1, i + 3), 16));
                    i += 2;
                } else {
                    out.write(c);
                }
            }
            return out.toByteArray();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
