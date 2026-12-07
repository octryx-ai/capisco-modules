package ai.octryx.capisco.modules.mail.store;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Loop protection for automatic mail (RFC 3834): at most a few automatic mails per sender identity and recipient per
 * hour, and none to an address whose last mail to us was itself automatic.
 */
public final class SendThrottle {

    private static final Duration WINDOW = Duration.ofHours(1);
    private static final Duration AUTOMATIC_MEMORY = Duration.ofDays(1);

    private final ModuleRecords records;
    private final Clock clock;
    private final int perHour;

    public SendThrottle(ModuleRecords records, Clock clock, int perHour) {
        this.records = records;
        this.clock = clock;
        this.perHour = perHour;
    }

    /** Why an automatic mail to this recipient must not go now; null when it may. */
    public String refusal(String identityId, String recipient) {
        Instant now = clock.instant();
        String address = recipient.toLowerCase(Locale.ROOT);
        var automatic = records.find(MailCollections.AUTOMATIC_SENDERS, address);
        if (automatic.isPresent() && Instant.parse(automatic.get().text("at")).isAfter(now.minus(AUTOMATIC_MEMORY))) {
            return "the last mail from this address was automatic";
        }
        long recent = recentSends(identityId, address, now).size();
        return recent >= perHour ? "more than " + perHour + " automatic mails within an hour" : null;
    }

    /** Counts an automatic mail to the recipient. */
    public void sent(String identityId, String recipient) {
        Instant now = clock.instant();
        String address = recipient.toLowerCase(Locale.ROOT);
        List<String> times = new ArrayList<>(recentSends(identityId, address, now));
        times.add(now.toString());
        records.put(MailCollections.THROTTLE, identityId + "|" + address, null, "COUNT", Map.of("times", times));
    }

    /** Remembers that this address just sent an automatic mail, e.g. an absence notice. */
    public void automaticFrom(String sender) {
        if (sender == null) return;
        records.put(MailCollections.AUTOMATIC_SENDERS, sender.toLowerCase(Locale.ROOT), null, "AUTOMATIC",
                Map.of("at", clock.instant().toString()));
    }

    /** A personal mail from the address lifts the block that its automatic mail set. */
    public void personalFrom(String sender) {
        if (sender != null) records.delete(MailCollections.AUTOMATIC_SENDERS, sender.toLowerCase(Locale.ROOT));
    }

    private List<String> recentSends(String identityId, String address, Instant now) {
        return records.find(MailCollections.THROTTLE, identityId + "|" + address)
                .map(r -> Values.strings(r.data(), "times")).orElse(List.of()).stream()
                .filter(t -> Instant.parse(t).isAfter(now.minus(WINDOW))).toList();
    }
}
