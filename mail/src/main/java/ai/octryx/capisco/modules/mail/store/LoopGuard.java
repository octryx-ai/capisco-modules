package ai.octryx.capisco.modules.mail.store;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords;
import ai.octryx.capisco.modules.mail.MailProtection;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Rate limits with a cool-down, kept per key in the record store: a key may count at most {@code limit} events per
 * hour; the event that exceeds it starts a cool-down during which the key is refused, however quiet it becomes.
 */
public final class LoopGuard {

    /** What a counted event may do: go ahead, or not, and whether this event started the cool-down. */
    public record Verdict(boolean allowed, boolean startedCooldown, Instant until, String reason) {
        static Verdict allow() {
            return new Verdict(true, false, null, null);
        }
    }

    private static final Duration WINDOW = Duration.ofHours(1);

    private final ModuleRecords records;
    private final Clock clock;
    private final MailProtection limits;

    public LoopGuard(ModuleRecords records, Clock clock, MailProtection limits) {
        this.records = records;
        this.clock = clock;
        this.limits = limits;
    }

    /** A personal mail from {@code sender} to the mailbox: may it start workflows? */
    public Verdict inbound(long accountId, String sender) {
        if (sender == null) return Verdict.allow();
        return count("in|a" + accountId + "|" + sender.toLowerCase(Locale.ROOT), limits.senderPerHour(),
                "more than " + limits.senderPerHour() + " mails from " + sender + " within an hour");
    }

    /** The cool-down end of a key, when one runs now. */
    public Optional<Instant> coolingUntil(String key) {
        Instant now = clock.instant();
        return records.find(MailCollections.LOOP, key).map(r -> r.text("coolUntil")).filter(Objects::nonNull)
                .map(Instant::parse).filter(until -> until.isAfter(now));
    }

    /** Starts a cool-down for a key without counting, e.g. when another limit tripped for it. */
    public Instant startCooldown(String key) {
        Instant until = clock.instant().plus(Duration.ofMinutes(limits.cooldownMinutes()));
        records.put(MailCollections.LOOP, key, null, "COOLING", Map.of("times", List.of(), "coolUntil", until.toString()));
        return until;
    }

    /** Events of a key within the last hour. */
    public List<String> recent(String key) {
        Instant from = clock.instant().minus(WINDOW);
        return records.find(MailCollections.LOOP, key).map(r -> Values.strings(r.data(), "times")).orElse(List.of())
                .stream().filter(t -> Instant.parse(t).isAfter(from)).toList();
    }

    /** Remembers one event of a key, keeping at most what the limit needs. */
    public void remember(String key, int limit) {
        List<String> times = new ArrayList<>(recent(key));
        times.add(clock.instant().toString());
        if (times.size() > limit + 1) times = times.subList(times.size() - limit - 1, times.size());
        records.put(MailCollections.LOOP, key, null, "COUNTING", Map.of("times", times));
    }

    private Verdict count(String key, int limit, String reason) {
        Optional<Instant> cooling = coolingUntil(key);
        if (cooling.isPresent()) return new Verdict(false, false, cooling.get(), reason);
        remember(key, limit);
        if (recent(key).size() <= limit) return Verdict.allow();
        return new Verdict(false, true, startCooldown(key), reason);
    }
}
