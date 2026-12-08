package ai.octryx.capisco.modules.mail.store;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Typed reads of form values and record data. */
public final class Values {

    private Values() {
    }

    public static String text(Map<String, ?> values, String name) {
        Object value = values.get(name);
        if (value == null) return null;
        String text = String.valueOf(value).strip();
        return text.isEmpty() ? null : text;
    }

    public static String text(Map<String, ?> values, String name, String fallback) {
        String value = text(values, name);
        return value == null ? fallback : value;
    }

    public static int number(Map<String, ?> values, String name, int fallback) {
        String value = text(values, name);
        try {
            return value == null ? fallback : Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static long longNumber(Map<String, ?> values, String name, long fallback) {
        String value = text(values, name);
        try {
            return value == null ? fallback : Long.parseLong(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static Long optionalLong(Map<String, ?> values, String name) {
        String value = text(values, name);
        try {
            return value == null ? null : Long.valueOf(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static boolean flag(Map<String, ?> values, String name, boolean fallback) {
        String value = text(values, name);
        return value == null ? fallback : value.equalsIgnoreCase("true") || value.equalsIgnoreCase("yes");
    }

    /** A comma or line separated list, trimmed and lower case. */
    public static List<String> lowerList(Map<String, ?> values, String name) {
        String value = text(values, name);
        if (value == null) return List.of();
        return Arrays.stream(value.split("[,;\\s]+")).map(String::strip).filter(v -> !v.isEmpty())
                .map(v -> v.toLowerCase(Locale.ROOT)).distinct().toList();
    }

    /** A list value of record data (a JSON array) as strings. */
    public static List<String> strings(Map<String, ?> values, String name) {
        Object value = values.get(name);
        if (value instanceof List<?> list) return list.stream().map(String::valueOf).toList();
        return List.of();
    }
}
