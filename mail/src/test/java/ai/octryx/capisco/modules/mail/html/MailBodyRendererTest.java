package ai.octryx.capisco.modules.mail.html;

import ai.octryx.capisco.modules.mail.support.TestHost;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MailBodyRendererTest {

    private final MailBodyRenderer renderer = new MailBodyRenderer(new TestHost(), Set.of("static.example.test"));

    @Test
    void rendersLayoutAndPlainAlternativeFromTheSameHtml() {
        var layout = new MailLayout("custom", "Support", 1L, null, """
                <table style="max-width:600px"><tr><td>
                <h2>{{identity.name}}</h2><div>{{message}}</div><div>{{signature}}</div>
                <div>{{conversation.reference}} · {{user.name}} · {{date}}</div>
                <div style="color:{{brand.accent}}">{{brand.footer}}</div>{{brand.logo}}
                </td></tr></table>
                """, "https://static.example.test/logo.png", null, "#123456", "Customer support");
        var values = Map.of("identity.name", "Support <East>", "user.name", "A & B",
                "conversation.reference", "C-123", "date", "2026-12-07");
        var body = renderer.render(layout, "<div>Hello<br>Thanks!</div>", "<b>Sam</b>", values, false);
        var doc = Jsoup.parseBodyFragment(body.html());
        assertEquals("Support <East>", doc.selectFirst("h2").text());
        assertEquals("https://static.example.test/logo.png", doc.selectFirst("img").attr("src"));
        assertTrue(body.html().contains("max-width: 600px"));
        assertTrue(body.html().contains("color: #123456"));
        assertTrue(body.text().contains("Hello\nThanks!"));
        assertTrue(body.text().contains("C-123 · A & B · 2026-12-07"));
        assertTrue(body.text().endsWith("Customer support"), body.text());
        assertFalse(body.text().contains("<b>"));
    }

    @Test
    void markdownAndLimitedHtmlSignaturesProduceSafeHtmlAndReadableText() {
        String html = renderer.signature("**{{user.name}}**\n[Help](https://example.test/help)\n<i>Support</i>",
                Map.of("user.name", "Sam <West>"));
        assertTrue(html.contains("<strong>Sam &lt;West&gt;</strong>"), html);
        assertTrue(html.contains("<i>Support</i>"));
        assertEquals("Sam <West>\nHelp (https://example.test/help)\nSupport", renderer.plainSignature(html));
    }

    @Test
    void rejectsTemplatesWithoutVisibleMessageSlot() {
        assertDoesNotThrow(() -> renderer.validateTemplate(MailLayout.DEFAULT_TEMPLATE));
        assertThrows(IllegalArgumentException.class,
                () -> renderer.validateTemplate("<a href=\"https://example.test/{{message}}\">No body</a>"));
        assertThrows(IllegalArgumentException.class, () -> renderer.validateTemplate("<style>{{message}}</style>"));
    }
}
