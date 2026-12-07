package ai.octryx.capisco.modules.mail.parse;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns bytes of a declared (or missing) charset into text the way mail clients do: Latin-1 labels are read as
 * Windows-1252, unknown or missing labels as UTF-8 when the bytes are valid UTF-8 and as Windows-1252 otherwise.
 */
public final class TextDecoding {

    private static final Charset WINDOWS_1252 = Charset.forName("windows-1252");
    private static final Pattern CHARSET = Pattern.compile("(?i)charset\\s*=\\s*\"?([^\";\\s]+)");
    private static final Pattern CONTROLS = Pattern.compile("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]");

    private TextDecoding() {
    }

    public static String decode(byte[] bytes, String declared) {
        Charset charset = lookup(declared);
        String text;
        if (charset == null || charset.equals(StandardCharsets.US_ASCII)) {
            text = guess(bytes);
        } else if (charset.equals(StandardCharsets.ISO_8859_1)) {
            text = new String(bytes, WINDOWS_1252);
        } else {
            text = new String(bytes, charset);
        }
        return withoutControls(text);
    }

    /** UTF-8 when the bytes are valid UTF-8, Windows-1252 otherwise. */
    public static String guess(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, WINDOWS_1252);
        }
    }

    /** The charset parameter of a Content-Type value, even when the rest of it cannot be parsed. */
    public static String charsetOf(String contentType) {
        if (contentType == null) return null;
        Matcher m = CHARSET.matcher(contentType);
        return m.find() ? m.group(1) : null;
    }

    /** Control characters other than tab and line ends are dropped; text stores refuse some of them (NUL). */
    public static String withoutControls(String text) {
        return text == null ? null : CONTROLS.matcher(text).replaceAll("");
    }

    static Charset lookup(String name) {
        if (name == null || name.isBlank()) return null;
        String clean = name.strip().replace("\"", "").replace("'", "").toLowerCase(Locale.ROOT);
        try {
            return Charset.forName(clean);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
