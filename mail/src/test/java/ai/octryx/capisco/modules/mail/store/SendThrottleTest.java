package ai.octryx.capisco.modules.mail.store;

import ai.octryx.capisco.modules.mail.MailProtection;
import ai.octryx.capisco.modules.mail.support.MemoryRecords;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SendThrottleTest {

    Instant now = Instant.parse("2026-12-07T10:00:00Z");
    final Clock clock = new Clock() {
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    };
    final MemoryRecords records = new MemoryRecords();
    final LoopGuard guard = new LoopGuard(records, clock, new MailProtection(20, 60, 5, 30, List.of()));
    final SendThrottle throttle = new SendThrottle(records, clock, 2, 5, guard);

    @Test
    @DisplayName("Too many automatic mails to one address start a cool-down that holds even when it gets quiet")
    void cooldown() {
        throttle.sent("id-1", "Ann@Example.test");
        throttle.sent("id-1", "ann@example.test");
        String refused = throttle.refusal("id-1", "ann@example.test");
        assertNotNull(refused);
        assertTrue(refused.contains("paused until 2026-12-07T11:00:00Z"), refused);
        now = now.plusSeconds(3700);
        assertNull(throttle.refusal("id-1", "ann@example.test"), "after the cool-down and the hour it may go again");
    }

    @Test
    @DisplayName("An identity has an hourly ceiling; an automatic sender is not answered automatically for a day")
    void ceilingAndAutomaticSender() {
        for (int i = 0; i < 5; i++) throttle.sent("id-1", "r" + i + "@example.test");
        assertTrue(throttle.refusal("id-1", "new@example.test").contains("identity"));
        assertNull(throttle.refusal("id-2", "new@example.test"));
        throttle.automaticFrom("bot@example.test");
        assertTrue(throttle.refusal("id-2", "bot@example.test").contains("automatic"));
        now = now.plusSeconds(86_500);
        assertNull(throttle.refusal("id-2", "bot@example.test"));
    }
}
