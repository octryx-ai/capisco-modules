package ai.octryx.capisco.modules.mail.html;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

public final class RasterImage {

    public static final int MAX_BYTES = 64 * 1024;

    private RasterImage() {
    }

    public static boolean allowed(String type, byte[] bytes) {
        if (bytes.length < 12 || bytes.length > MAX_BYTES) return false;
        return switch (type) {
            case "image/png" -> (bytes[0] & 255) == 137 && prefix(bytes, 1, "PNG\r\n\u001a\n");
            case "image/jpeg" -> (bytes[0] & 255) == 255 && (bytes[1] & 255) == 216 && (bytes[2] & 255) == 255;
            case "image/gif" -> prefix(bytes, 0, "GIF87a") || prefix(bytes, 0, "GIF89a");
            case "image/webp" -> prefix(bytes, 0, "RIFF") && prefix(bytes, 8, "WEBP");
            default -> false;
        };
    }

    static boolean allowedDataUrl(String url) {
        if (url.length() > 32 + ((MAX_BYTES + 2) / 3) * 4) return false;
        int comma = url.indexOf(',');
        if (comma < 0 || !url.substring(0, comma).endsWith(";base64")) return false;
        try {
            return allowed(url.substring(5, comma - 7), Base64.getDecoder().decode(url.substring(comma + 1)));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public static String dataUrl(String type, byte[] bytes) {
        return "data:" + type + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    private static boolean prefix(byte[] bytes, int offset, String prefix) {
        return new String(bytes, offset, prefix.length(), StandardCharsets.US_ASCII).equals(prefix);
    }
}
