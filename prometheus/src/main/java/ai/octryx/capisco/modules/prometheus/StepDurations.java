package ai.octryx.capisco.modules.prometheus;

import ai.octryx.capisco.moduleapi.connector.ConnectorException;

/** Durations of a range query: "5m"-style texts in seconds, and steps rounded up to values the store answers fast. */
final class StepDurations {

    static final long[] NICE_STEPS = {15, 30, 60, 120, 300, 600, 900, 1800, 3600, 10800, 21600, 43200, 86400};

    private StepDurations() {}

    static long seconds(String text) {
        if (text == null || !text.matches("[1-9][0-9]{0,4}[smhd]")) {
            throw new ConnectorException(ConnectorException.BAD_REQUEST, "invalidParams", "Invalid duration");
        }
        long n = Long.parseLong(text.substring(0, text.length() - 1));
        return switch (text.charAt(text.length() - 1)) {
            case 's' -> n;
            case 'm' -> n * 60;
            case 'h' -> n * 3600;
            default -> n * 86400;
        };
    }

    static long nice(long seconds) {
        for (long s : NICE_STEPS) if (s >= seconds) return s;
        return NICE_STEPS[NICE_STEPS.length - 1] * ceilDiv(seconds, NICE_STEPS[NICE_STEPS.length - 1]);
    }

    static long ceilDiv(long a, long b) {
        return Math.max(1, (a + b - 1) / b);
    }
}
