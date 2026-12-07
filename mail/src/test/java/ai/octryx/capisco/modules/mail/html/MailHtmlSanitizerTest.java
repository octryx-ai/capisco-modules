package ai.octryx.capisco.modules.mail.html;

import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Base64;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MailHtmlSanitizerTest {

    private static final String PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+j1ioAAAAASUVORK5CYII=";
    private final MailHtmlSanitizer sanitizer = new MailHtmlSanitizer(Set.of("img.example.test"));

    @ParameterizedTest
    @ValueSource(strings = {
            "<script>alert(1)</script>", "<style>body{display:none}</style>",
            "<svg onload='alert(1)'></svg>", "<iframe srcdoc='<script>alert(1)</script>'></iframe>",
            "<math><mi onclick='alert(1)'>x</mi></math>",
            "<a href='java&#x09;script:alert(1)'>bad</a>", "<a href='data:text/html,hi'>bad</a>",
            "<a href='//example.test'>relative</a>", "<a href='http://example.test'>insecure</a>",
            "<img src='https://img.example.test.evil.test/a'>", "<img src='https://img.example.test@evil.test/a'>",
            "<img src='data:image/svg+xml;base64,PHN2Zz4='>", "<img src='data:image/png;base64,PHN2Zz4='>",
            "<img src='cid:unknown@capisco'>", "<form action='https://example.test'><input></form>"
    })
    void removesActiveOrDisallowedMarkup(String payload) {
        var output = Jsoup.parseBodyFragment(sanitizer.clean(payload, Set.of()));
        assertTrue(output.select("script,style,svg,math,iframe,form,input,img,[href],[onclick],[onload]").isEmpty(),
                output.body().html());
    }

    @Test
    void stripsExecutableCssAndAttributesButKeepsSafeStyles() {
        String html = sanitizer.clean("""
                <table background="https://example.test/x" style="max-width:600px;background-image:url(https://example.test/x);
                  color:expression(alert(1));padding:12px;position:fixed">
                <tr><td onclick="alert(1)">Content</td></tr></table>
                <img src="https://img.example.test/logo.png" srcset="https://example.test/other" onerror="alert(1)">
                <a href="mailto:help@example.test">Help</a><a href="https://example.test/help">Website</a>
                """, Set.of());
        var doc = Jsoup.parseBodyFragment(html);
        assertEquals("max-width: 600px; padding: 12px", doc.selectFirst("table").attr("style"));
        assertTrue(doc.select("[onerror],[onclick],[background],[srcset]").isEmpty());
        assertEquals(2, doc.select("a[href]").size());
        assertEquals(1, doc.select("img[src]").size());
    }

    @Test
    void acceptsKnownCidAndSmallRasterData() {
        byte[] largePng = new byte[RasterImage.MAX_BYTES + 1];
        System.arraycopy(Base64.getDecoder().decode(PNG), 0, largePng, 0, 12);
        String markup = "<img src='cid:logo@capisco'><img src='data:image/png;base64," + PNG
                + "'><img src='" + RasterImage.dataUrl("image/png", largePng) + "'>";
        var images = Jsoup.parseBodyFragment(sanitizer.clean(markup, Set.of("logo@capisco"))).select("img");
        assertEquals(2, images.size());
        assertEquals("cid:logo@capisco", images.getFirst().attr("src"));
        assertEquals("data:image/png;base64," + PNG, images.getLast().attr("src"));
    }
}
