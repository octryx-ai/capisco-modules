package ai.octryx.capisco.modules.mail.send;

import ai.octryx.capisco.moduleapi.channel.DeliveryReport;
import ai.octryx.capisco.moduleapi.channel.DeliveryReport.RecipientOutcome;
import ai.octryx.capisco.moduleapi.channel.RecipientStatus;
import ai.octryx.capisco.modules.mail.MailSettings;
import ai.octryx.capisco.modules.mail.config.ServerAddress;
import ai.octryx.capisco.modules.mail.net.MailLogins;
import ai.octryx.capisco.modules.mail.net.MailSessions;
import jakarta.mail.*;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;

import java.util.*;

/**
 * Sends over SMTP and reports per recipient: accepted, deferred on 4xx, rejected on 5xx. A failure before the
 * message is handed over is deferred; a connection that breaks during the hand-over is uncertain, because the
 * server may already have taken the message.
 */
public final class SmtpTransport {

    /** Builds the message for the session the transport opened. */
    @FunctionalInterface
    public interface MessageSource {
        MimeMessage build(Session session) throws MessagingException;
    }

    private final MailLogins logins;
    private final MailSettings settings;

    public SmtpTransport(MailLogins logins, MailSettings settings) {
        this.logins = logins;
        this.settings = settings;
    }

    public DeliveryReport send(ServerAddress server, String envelopeFrom, MessageSource source, List<String> recipients) {
        Transport transport;
        MimeMessage message;
        try {
            Session session = MailSessions.session("smtp", server, logins.approve(server), settings);
            session.getProperties().put("mail.smtp.from", envelopeFrom);
            message = source.build(session);
            transport = session.getTransport("smtp");
            transport.connect(server.host(), server.port(), server.username(), logins.secret(server));
        } catch (Exception e) {
            return DeliveryReport.all(recipients, RecipientStatus.DEFERRED, "not sent: " + e.getMessage());
        }
        try {
            transport.sendMessage(message, addresses(recipients));
            return DeliveryReport.all(recipients, RecipientStatus.ACCEPTED, "250 accepted");
        } catch (SendFailedException e) {
            return partial(e, recipients);
        } catch (MessagingException e) {
            return DeliveryReport.all(recipients, RecipientStatus.UNCERTAIN, "connection lost while sending: " + e.getMessage());
        } finally {
            try {
                transport.close();
            } catch (MessagingException ignored) {
                // the outcome is already known
            }
        }
    }

    /** Opens and closes a connection with login, for the profile's test button. */
    public void check(ServerAddress server) throws MessagingException {
        Session session = MailSessions.session("smtp", server, logins.approve(server), settings);
        try (Transport transport = session.getTransport("smtp")) {
            transport.connect(server.host(), server.port(), server.username(), logins.secret(server));
        }
    }

    static DeliveryReport partial(SendFailedException e, List<String> recipients) {
        Map<String, RecipientOutcome> out = new LinkedHashMap<>();
        for (Address a : nonNull(e.getValidSentAddresses())) {
            put(out, a, RecipientStatus.ACCEPTED, "250 accepted");
        }
        for (Address a : nonNull(e.getValidUnsentAddresses())) {
            put(out, a, RecipientStatus.DEFERRED, "not sent after another recipient failed");
        }
        Exception next = e;
        int guard = 0;
        while (next instanceof MessagingException m && guard++ < 200) {
            if (m instanceof SMTPAddressFailedException failed) {
                put(out, failed.getAddress(), status(failed.getReturnCode()), clip(failed.getMessage()));
            }
            next = m.getNextException();
        }
        int code = e instanceof SMTPSendFailedException s ? s.getReturnCode() : 0;
        for (String r : recipients) {
            out.putIfAbsent(r, new RecipientOutcome(r, code >= 500 ? RecipientStatus.REJECTED : RecipientStatus.DEFERRED,
                    clip(e.getMessage())));
        }
        return new DeliveryReport(new ArrayList<>(out.values()));
    }

    private static RecipientStatus status(int code) {
        return code >= 500 ? RecipientStatus.REJECTED : RecipientStatus.DEFERRED;
    }

    private static void put(Map<String, RecipientOutcome> out, Address a, RecipientStatus status, String detail) {
        if (a instanceof InternetAddress ia) {
            String address = ia.getAddress().toLowerCase(Locale.ROOT);
            out.put(address, new RecipientOutcome(address, status, detail));
        }
    }

    private static Address[] nonNull(Address[] addresses) {
        return addresses == null ? new Address[0] : addresses;
    }

    private static Address[] addresses(List<String> recipients) throws MessagingException {
        Address[] out = new Address[recipients.size()];
        for (int i = 0; i < out.length; i++) out[i] = new InternetAddress(recipients.get(i), true);
        return out;
    }

    private static String clip(String text) {
        if (text == null) return null;
        String clean = text.replaceAll("\\s+", " ").strip();
        return clean.length() > 300 ? clean.substring(0, 300) : clean;
    }
}
