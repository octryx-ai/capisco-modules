package ai.octryx.capisco.modules.prometheus;

import java.time.Instant;

/** The timestamp and the value of one sample in the store's answer, as ISO instant and finite number. */
final class SampleValues {

    private SampleValues() {}

    static String time(Json ts) {
        try {
            double seconds = ts.isNumber() ? ts.asDouble() : Double.parseDouble(ts.asText());
            return Instant.ofEpochMilli(Math.round(seconds * 1000)).toString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** "NaN", "+Inf", "-Inf" and anything unreadable become null - no invented numbers. */
    static Double number(Json v) {
        try {
            double d = Double.parseDouble(v.asText());
            return Double.isFinite(d) ? d : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
