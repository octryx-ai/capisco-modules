package ai.octryx.capisco.modules.mail.parse;

import ai.octryx.capisco.modules.mail.MailSettings;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Real mail is often broken: folded headers, wrong or unknown charsets, damaged parts. Read what can be read. */
class MimeEdgeCaseTest {

    final MimeReader reader = new MimeReader(MailSettings.defaults());

    static byte[] crlf(String text, Charset charset) {
        return text.replace("\n", "\r\n").getBytes(charset);
    }

    static byte[] join(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.writeBytes(p);
        return out.toByteArray();
    }

    @Test
    @DisplayName("Folded headers: subject, sender name, a Message-ID on its own line and an id without brackets")
    void foldedHeaders() throws Exception {
        ParsedMail m = reader.read(crlf("""
                From: "Ann
                 Customer" <ann@example.test>
                To: team@example.test,
                \tother@example.test
                Subject: A very long subject that a client
                 folded over
                \tthree lines
                Message-ID:
                 <folded.1@example.test>
                In-Reply-To: parent.2@team.test

                Body
                """, StandardCharsets.US_ASCII));
        assertEquals("A very long subject that a client folded over three lines", m.subject());
        assertEquals("Ann Customer", m.fromName());
        assertEquals("<folded.1@example.test>", m.messageId());
        assertEquals(List.of("team@example.test", "other@example.test"), m.to());
        assertEquals(List.of("<parent.2@team.test>"), m.inReplyTo(), "a bare id is read leniently");
    }

    @Test
    @DisplayName("Encoded words split inside a character, an unknown charset, and raw UTF-8 or Latin-1 headers")
    void headerCharsets() throws Exception {
        ParsedMail split = reader.read(crlf("""
                From: =?UTF-8?B?w6k=?= <a@example.test>
                Subject: =?UTF-8?Q?Caf=C3?= =?UTF-8?Q?=A9_menu?=
                Message-ID: <s1@example.test>

                x
                """, StandardCharsets.US_ASCII));
        assertEquals("Café menu", split.subject(), "bytes of one character in two encoded words are joined");
        assertEquals("é", split.fromName());

        ParsedMail unknown = reader.read(crlf("""
                From: a@example.test
                Subject: =?x-unknown-charset?Q?plain_text?=
                Message-ID: <s2@example.test>

                x
                """, StandardCharsets.US_ASCII));
        assertEquals("plain text", unknown.subject());

        ParsedMail rawUtf8 = reader.read(crlf("""
                From: Zoë <zoe@example.test>
                Subject: Café 東京
                Message-ID: <s3@example.test>

                x
                """, StandardCharsets.UTF_8));
        assertEquals("Café 東京", rawUtf8.subject());
        assertEquals("Zoë", rawUtf8.fromName());

        ParsedMail rawLatin1 = reader.read(crlf("""
                From: a@example.test
                Subject: Café crème
                Message-ID: <s4@example.test>

                x
                """, StandardCharsets.ISO_8859_1));
        assertEquals("Café crème", rawLatin1.subject());
    }

    @Test
    @DisplayName("Body charsets: Latin-1 labels read as Windows-1252, unknown or missing labels guessed, NUL removed")
    void bodyCharsets() throws Exception {
        byte[] head = crlf("""
                From: a@example.test
                Message-ID: <b1@example.test>
                Content-Type: text/plain; charset=iso-8859-1

                """, StandardCharsets.US_ASCII);
        ParsedMail labelled = reader.read(join(head, "“quoted” €5".getBytes(Charset.forName("windows-1252"))));
        assertEquals("“quoted” €5", labelled.bodyText().strip());

        ParsedMail unknown = reader.read(join(crlf("""
                From: a@example.test
                Message-ID: <b2@example.test>
                Content-Type: text/plain; charset="x-made-up"

                """, StandardCharsets.US_ASCII), "naïve résumé".getBytes(StandardCharsets.UTF_8)));
        assertEquals("naïve résumé", unknown.bodyText().strip());

        ParsedMail unlabelled = reader.read(join(crlf("""
                From: a@example.test
                Message-ID: <b3@example.test>

                """, StandardCharsets.US_ASCII), "über\u0000all".getBytes(StandardCharsets.UTF_8)));
        assertEquals("überall", unlabelled.bodyText().strip(), "text stores refuse NUL characters");
    }

    @Test
    @DisplayName("Damaged parts: a missing end boundary, a bad content type, a file that cannot be decoded")
    void damagedParts() throws Exception {
        ParsedMail m = reader.read(crlf("""
                From: a@example.test
                Message-ID: <d1@example.test>
                Content-Type: multipart/mixed; boundary="m"

                --m
                Content-Type: text/plain; charset

                The text survives
                --m
                Content-Type: application/pdf; name="report.pdf"
                Content-Disposition: attachment; filename="report.pdf"
                Content-Transfer-Encoding: x-made-up-encoding

                %PDF
                --m
                Content-Type: text/plain; name="notes.txt"
                Content-Disposition: attachment; filename="=?UTF-8?Q?n=C3=B6tes.txt?="

                kept
                """, StandardCharsets.US_ASCII));
        assertEquals("The text survives", m.bodyText().strip(), "a text part with a broken type is still text");
        assertEquals(List.of("nötes.txt"), m.attachments().stream().map(a -> a.filename()).toList());
        assertTrue(m.trace().problems().stream().anyMatch(p -> p.contains("report.pdf")), String.valueOf(m.trace()));
    }

    @Test
    @DisplayName("An unreadable structure is broken; the degraded reading keeps headers and the raw text")
    void brokenStructure() throws Exception {
        byte[] raw = crlf("""
                From: a@example.test
                Subject: Structure lost
                Message-ID: <x1@example.test>
                Content-Type: multipart/mixed; boundary="never-used"

                Only plain words here.
                """, StandardCharsets.US_ASCII);
        MimeLimitException broken = assertThrows(MimeLimitException.class, () -> reader.read(raw));
        assertEquals(MimeLimitException.Kind.BROKEN, broken.kind());
        ParsedMail degraded = reader.readDegraded(raw);
        assertEquals("Structure lost", degraded.subject());
        assertTrue(degraded.bodyText().contains("Only plain words here."));
        assertTrue(degraded.attachments().isEmpty());

        byte[] noSender = crlf("""
                Subject: Who wrote this
                Message-ID: <x2@example.test>

                text
                """, StandardCharsets.US_ASCII);
        assertEquals(MimeLimitException.Kind.BROKEN,
                assertThrows(MimeLimitException.class, () -> reader.read(noSender)).kind());
        var tiny = new MailSettings(100, 100, 8, 1000, 10, 5, List.of(), null, 3, null, null, null, 30);
        assertEquals(MimeLimitException.Kind.OVERSIZED,
                assertThrows(MimeLimitException.class, () -> new MimeReader(tiny).read(new byte[200])).kind());
    }

    @Test
    @DisplayName("Trace facts: aliases we were reached at, relay count, and a fingerprint without the trace headers")
    void traceAndFingerprint() throws Exception {
        String body = """
                From: a@example.test
                To: sales@team.test
                Subject: Same
                Message-ID: <t1@example.test>

                Same content
                """;
        ParsedMail first = reader.read(crlf("Received: from a by b\nReceived: from b by c\nDelivered-To: support@team.test\n"
                + "X-Original-To: Sales@team.test\n" + body, StandardCharsets.US_ASCII));
        ParsedMail again = reader.read(crlf("Received: from x by y\nReturn-Path: <a@example.test>\n" + body,
                StandardCharsets.US_ASCII));
        assertEquals(List.of("support@team.test", "sales@team.test"), first.trace().deliveredTo());
        assertEquals(2, first.trace().hops());
        assertNotEquals(first.sha256(), again.sha256(), "the raw bytes differ");
        assertEquals(first.trace().fingerprint(), again.trace().fingerprint(), "the message itself is the same");
        ParsedMail changed = reader.read(crlf(body.replace("Same content", "Other content"), StandardCharsets.US_ASCII));
        assertNotEquals(first.trace().fingerprint(), changed.trace().fingerprint());
    }
}
