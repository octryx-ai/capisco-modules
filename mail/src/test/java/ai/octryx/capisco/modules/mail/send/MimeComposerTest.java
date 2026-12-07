package ai.octryx.capisco.modules.mail.send;

import ai.octryx.capisco.moduleapi.messaging.FileContent;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.modules.mail.config.MailIdentity;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class MimeComposerTest {

    final MailIdentity identity = MailIdentity.from(new StoredRecord("x", "id-1", null, null, Map.of("name", "Desk",
            "workspaceId", "1", "fromAddress", "desk@team.test", "fromName", "Service desk", "replyTo", "reply@team.test",
            "profile", "p"), 0, null, null));

    @Test
    @DisplayName("The queued Message-ID is kept, threading and Auto-Submitted headers are set, files attached")
    void headers() throws Exception {
        var draft = new MimeComposer.Draft(identity, "<C-1.abc.def@team.test>", List.of("a@example.test"),
                List.of("b@example.test"), "Re: Help [C-1]", "Text", null, "<p@example.test>",
                List.of("<r@example.test>", "<p@example.test>"), true,
                List.of(new FileContent("f1", "notes.txt", "text/plain", "hello".getBytes())));
        var message = MimeComposer.compose(Session.getInstance(new Properties()), draft);
        message.saveChanges();
        assertEquals("<C-1.abc.def@team.test>", message.getMessageID(), "saving again keeps the id");
        assertEquals("<p@example.test>", message.getHeader("In-Reply-To")[0]);
        assertEquals("<r@example.test> <p@example.test>", message.getHeader("References")[0]);
        assertEquals("auto-replied", message.getHeader("Auto-Submitted")[0]);
        assertEquals("Service desk <reply@team.test>", message.getReplyTo()[0].toString());
        var parts = (MimeMultipart) message.getContent();
        assertEquals("notes.txt", parts.getBodyPart(1).getFileName());
    }

    @Test
    @DisplayName("A mail with HTML carries a plain-text and an HTML alternative")
    void htmlAndTextAlternatives() throws Exception {
        var draft = new MimeComposer.Draft(identity, "<h@team.test>", List.of("a@example.test"), List.of(), "Hello",
                "Hello Ann", "<p>Hello <strong>Ann</strong></p>", null, List.of(), false, List.of());
        var message = MimeComposer.compose(Session.getInstance(new Properties()), draft);
        assertTrue(message.getContentType().startsWith("multipart/alternative"), message.getContentType());
        var parts = (MimeMultipart) message.getContent();
        assertEquals(2, parts.getCount());
        assertTrue(parts.getBodyPart(0).isMimeType("text/plain"));
        assertTrue(parts.getBodyPart(1).isMimeType("text/html"));
        assertEquals("Hello Ann", parts.getBodyPart(0).getContent().toString().strip());
    }

    @Test
    @DisplayName("Line breaks in a subject cannot add headers")
    void noHeaderInjection() throws Exception {
        var draft = new MimeComposer.Draft(identity, "<x@team.test>", List.of("a@example.test"), List.of(),
                "Hello\r\nBcc: victim@example.test", "Text", null, null, List.of(), false, List.of());
        var out = new ByteArrayOutputStream();
        MimeComposer.compose(Session.getInstance(new Properties()), draft).writeTo(out);
        String raw = out.toString();
        assertFalse(raw.contains("\r\nBcc:"), raw);
        assertNull(MimeComposer.compose(Session.getInstance(new Properties()), draft).getHeader("Auto-Submitted"),
                "a person's mail is not marked automatic");
    }
}
