package ai.octryx.capisco.modules.mail.store;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;

/**
 * Loop protection for automatic mail (RFC 3834): none to an address whose last mail to us was itself automatic, at
 * most a few per identity and recipient per hour (exceeding it starts a cool-down for the recipient), and at most a
 * set number per identity and hour overall.
 */
public final class SendThrottle {

    private static final Duration AUTOMATIC_MEMORY = Duration.ofDays(1);

    private final ModuleRecords records;
    private final Clock clock;
    private final int perHour;
    private final int identityPerHour;
    private final LoopGuard guard;

    public SendThrottle(ModuleRecords records, Clock clock, int perHour, int identityPerHour, LoopGuard guard) {
        this.records = records;
        this.clock = clock;
        this.perHour = perHour;
        this.identityPerHour = identityPerHour;
        this.guard = guard;
    }

    /** Why an automatic mail to this recipient must not go now; null when it may. */
    public String refusal(String identityId, String recipient) {
        Instant now = clock.instant();
        String address = recipient.toLowerCase(Locale.ROOT);
        var automatic = records.find(MailCollections.AUTOMATIC_SENDERS, address);
        if (automatic.isPresent() && Instant.parse(automatic.get().text("at")).isAfter(now.minus(AUTOMATIC_MEMORY))) {
            return "the last mail from this address was automatic";
        }
        var cooling = guard.coolingUntil(recipientKey(address));
        if (cooling.isPresent()) return "automatic mail to this address pauses until " + cooling.get();
        if (guard.recent(pairKey(identityId, address)).size() >= perHour) {
            Instant until = guard.startCooldown(recipientKey(address));
            return "more than " + perHour + " automatic mails within an hour; paused until " + until;
        }
        if (guard.recent(identityKey(identityId)).size() >= identityPerHour) {
            return "the identity sent " + identityPerHour + " automatic mails within an hour";
        }
        return null;
    }

    /** Counts an automatic mail to the recipient. */
    public void sent(String identityId, String recipient) {
        String address = recipient.toLowerCase(Locale.ROOT);
        guard.remember(pairKey(identityId, address), perHour);
        guard.remember(identityKey(identityId), identityPerHour);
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

    private static String pairKey(String identityId, String address) {
        return "out|" + identityId + "|" + address;
    }

    private static String identityKey(String identityId) {
        return "out|" + identityId;
    }

    private static String recipientKey(String address) {
        return "cool|" + address;
    }
}
