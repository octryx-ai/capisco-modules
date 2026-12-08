package ai.octryx.capisco.modules.mail.parse;

import ai.octryx.capisco.modules.mail.MailSettings;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MimeReaderTest {

    final MimeReader reader = new MimeReader(MailSettings.defaults());

    static byte[] mail(String text) {
        return text.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("Ids are kept exactly, folded References are read in order, HTML loses images and scripts")
    void headersAndHtml() throws Exception {
        ParsedMail m = reader.read(mail("""
                From: "Ann Customer" <Ann@Example.test>
                To: team@example.test
                Subject: =?UTF-8?Q?Gr=C3=BC=C3=9Fe?= [C-7KQ2M4XD]
                Message-ID: <Abc.123@Example.test>
                In-Reply-To: <parent@team.test>
                References: <root@team.test>
                 <parent@team.test> (comment)
                MIME-Version: 1.0
                Content-Type: multipart/alternative; boundary="b"

                --b
                Content-Type: text/plain; charset=UTF-8

                Hello there
                --b
                Content-Type: text/html; charset=UTF-8

                <p>Hello <img src="https://tracker.example.test/p.gif"><script>alert(1)</script><a href="https://x.test">x</a></p>
                --b--
                """));
        assertEquals("<Abc.123@Example.test>", m.messageId(), "the id is not changed in case");
        assertEquals(List.of("<root@team.test>", "<parent@team.test>"), m.references());
        assertEquals(List.of("<parent@team.test>"), m.inReplyTo());
        assertEquals("ann@example.test", m.fromAddress());
        assertEquals("Ann Customer", m.fromName());
        assertTrue(m.subject().startsWith("Grüße"));
        assertEquals("Hello there", m.bodyText().strip());
        assertFalse(m.bodyHtml().contains("<img"), "external images are blocked");
        assertFalse(m.bodyHtml().contains("script"));
        assertTrue(m.bodyHtml().contains("rel=\"nofollow\""));
    }

    @Test
    @DisplayName("Files become attachments with their names; limits on parts and nesting are enforced")
    void attachmentsAndLimits() throws Exception {
        ParsedMail m = reader.read(mail("""
                From: a@example.test
                Message-ID: <f1@example.test>
                Content-Type: multipart/mixed; boundary="m"

                --m
                Content-Type: text/plain

                see file
                --m
                Content-Type: text/plain; name="notes.txt"
                Content-Disposition: attachment; filename="notes.txt"

                file content
                --m--
                """));
        assertEquals(1, m.attachments().size());
        assertEquals("notes.txt", m.attachments().getFirst().filename());
        assertEquals("file content", new String(m.attachments().getFirst().content()).strip());

        var small = new MailSettings(1_000_000, 2, 8, 1000, 10, 5, List.of(), null, 3, null, null, null, 30);
        assertThrows(MimeLimitException.class, () -> new MimeReader(small).read(mail("""
                From: a@example.test
                Content-Type: multipart/mixed; boundary="m"

                --m
                Content-Type: text/plain

                a
                --m
                Content-Type: text/plain

                b
                --m--
                """)), "three parts exceed a limit of two");
        var tiny = new MailSettings(100, 100, 8, 1000, 10, 5, List.of(), null, 3, null, null, null, 30);
        assertThrows(MimeLimitException.class, () -> new MimeReader(tiny).read(new byte[200]));
        StringBuilder nested = new StringBuilder("From: a@example.test\nContent-Type: multipart/mixed; boundary=\"b0\"\n\n");
        for (int i = 0; i < 12; i++) nested.append("--b").append(i).append("\nContent-Type: multipart/mixed; boundary=\"b")
                .append(i + 1).append("\"\n\n");
        assertThrows(MimeLimitException.class, () -> reader.read(mail(nested.toString())), "too deeply nested");
    }

    @Test
    @DisplayName("A delivery status report names the original message and each recipient's fate")
    void deliveryReport() throws Exception {
        ParsedMail m = reader.read(mail("""
                From: MAILER-DAEMON@mx.example.test
                Return-Path: <>
                Message-ID: <dsn1@mx.example.test>
                Content-Type: multipart/report; report-type=delivery-status; boundary="r"

                --r
                Content-Type: text/plain

                Delivery failed.
                --r
                Content-Type: message/delivery-status

                Reporting-MTA: dns; mx.example.test
                Original-Envelope-Id: env-1

                Final-Recipient: rfc822; <Gone@Example.test>
                Action: failed
                Status: 5.1.1 (user unknown)
                Diagnostic-Code: smtp; 550 5.1.1 no such user

                --r
                Content-Type: text/rfc822-headers

                Message-ID: <C-7KQ2M4XD.abc@team.test>
                Subject: Re: Help

                --r--
                """));
        assertNotNull(m.deliveryReport());
        assertEquals("<C-7KQ2M4XD.abc@team.test>", m.deliveryReport().originalMessageId());
        assertEquals("env-1", m.deliveryReport().envelopeId());
        var r = m.deliveryReport().recipients().getFirst();
        assertEquals("gone@example.test", r.address());
        assertTrue(r.failed());
        assertEquals("5.1.1", r.status());
        assertEquals(MailClass.DELIVERY_REPORT, MailClassifier.classify(m));
    }
}
