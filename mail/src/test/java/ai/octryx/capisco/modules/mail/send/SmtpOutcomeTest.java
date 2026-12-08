package ai.octryx.capisco.modules.mail.send;

import ai.octryx.capisco.moduleapi.channel.DeliveryReport;
import ai.octryx.capisco.moduleapi.channel.RecipientStatus;
import jakarta.mail.Address;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.InternetAddress;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** A partly refused SMTP send becomes one outcome per recipient. */
class SmtpOutcomeTest {

    static Map<String, RecipientStatus> statuses(DeliveryReport report) {
        return report.recipients().stream().collect(Collectors.toMap(DeliveryReport.RecipientOutcome::address,
                DeliveryReport.RecipientOutcome::status));
    }

    @Test
    @DisplayName("Accepted, deferred on 4xx and rejected on 5xx, each for its own recipient")
    void perRecipient() throws Exception {
        var gone = new SMTPAddressFailedException(new InternetAddress("gone@example.test"), "RCPT TO", 550, "no such user");
        var busy = new SMTPAddressFailedException(new InternetAddress("busy@example.test"), "RCPT TO", 451, "try later");
        gone.setNextException(busy);
        var failed = new SMTPSendFailedException("DATA", 250, "partly sent", gone,
                new Address[]{new InternetAddress("ok@example.test")}, new Address[0],
                new Address[]{new InternetAddress("gone@example.test"), new InternetAddress("busy@example.test")});
        var report = SmtpTransport.partial(failed, List.of("ok@example.test", "gone@example.test", "busy@example.test"));
        assertEquals(Map.of("ok@example.test", RecipientStatus.ACCEPTED, "gone@example.test", RecipientStatus.REJECTED,
                "busy@example.test", RecipientStatus.DEFERRED), statuses(report));
    }

    @Test
    @DisplayName("A refusal without per-address detail follows the reply code for every open recipient")
    void wholeMessage() throws Exception {
        var refused = new SMTPSendFailedException("DATA", 554, "message refused", null, new Address[0], new Address[0],
                new Address[0]);
        assertEquals(Map.of("a@example.test", RecipientStatus.REJECTED),
                statuses(SmtpTransport.partial(refused, List.of("a@example.test"))));
        assertEquals(Map.of("a@example.test", RecipientStatus.DEFERRED),
                statuses(SmtpTransport.partial(new SendFailedException("later"), List.of("a@example.test"))));
    }
}
