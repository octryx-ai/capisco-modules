package ai.octryx.capisco.modules.mail.html;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.safety.Safelist;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;

public final class MailHtmlSanitizer {

    private static final Safelist HTML = new Safelist()
            .addTags("a", "b", "blockquote", "br", "caption", "code", "div", "em", "h1", "h2", "h3", "h4", "hr",
                    "i", "img", "li", "ol", "p", "pre", "s", "small", "span", "strong", "table", "tbody", "td",
                    "tfoot", "th", "thead", "tr", "u", "ul")
            .addAttributes(":all", "style", "title", "lang", "dir")
            .addAttributes("a", "href")
            .addEnforcedAttribute("a", "rel", "noopener noreferrer")
            .addAttributes("img", "src", "alt", "width", "height")
            .addAttributes("table", "role", "width", "align", "cellpadding", "cellspacing", "border")
            .addAttributes("td", "colspan", "rowspan", "align", "valign", "width")
            .addAttributes("th", "colspan", "rowspan", "align", "valign", "width");

    private static final Set<String> CSS = Set.of("color", "color-scheme", "background-color", "font-family",
            "font-size", "font-weight", "font-style", "line-height", "letter-spacing", "text-align", "text-decoration",
            "vertical-align", "width", "min-width", "max-width", "height", "max-height", "margin", "margin-top",
            "margin-right", "margin-bottom", "margin-left", "padding", "padding-top", "padding-right", "padding-bottom",
            "padding-left", "border", "border-top", "border-right", "border-bottom", "border-left", "border-radius",
            "border-color", "border-width", "border-style", "border-collapse", "border-spacing", "display",
            "overflow-wrap", "word-break", "white-space");

    private final Set<String> imageHosts;

    public MailHtmlSanitizer(Set<String> imageHosts) {
        this.imageHosts = Set.copyOf(imageHosts);
    }

    public String clean(String html, Set<String> contentIds) {
        var settings = new Document.OutputSettings().prettyPrint(false);
        Document doc = Jsoup.parseBodyFragment(Jsoup.clean(html, "", HTML, settings));
        doc.outputSettings(settings);
        for (Element element : doc.body().select("[style]")) {
            String style = inlineCss(element.attr("style"));
            if (style.isEmpty()) element.removeAttr("style");
            else element.attr("style", style);
        }
        for (Element link : doc.select("a[href]")) {
            String href = link.attr("href").strip();
            URI uri = uri(href);
            if (httpsHost(href) == null && (uri == null || !"mailto".equalsIgnoreCase(uri.getScheme())
                    || !uri.isOpaque() || uri.getRawSchemeSpecificPart().isBlank())) link.removeAttr("href");
            else link.attr("href", href);
        }
        for (Element image : doc.select("img")) {
            String src = image.attr("src").strip();
            if (!allowsImage(src, contentIds)) image.remove();
            else image.attr("src", src);
        }
        return doc.body().html();
    }

    public boolean allowsRemoteImage(String src) {
        String host = httpsHost(src);
        return host != null && imageHosts.contains(host.toLowerCase(Locale.ROOT));
    }

    private boolean allowsImage(String src, Set<String> contentIds) {
        if (src.startsWith("cid:")) return contentIds.contains(src.substring(4));
        if (src.startsWith("data:")) return RasterImage.allowedDataUrl(src);
        return allowsRemoteImage(src);
    }

    private static String httpsHost(String value) {
        URI uri = uri(value);
        return uri != null && "https".equalsIgnoreCase(uri.getScheme()) && uri.getUserInfo() == null
                ? uri.getHost() : null;
    }

    private static URI uri(String value) {
        try {
            return URI.create(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String inlineCss(String style) {
        StringJoiner out = new StringJoiner("; ");
        for (String declaration : style.split(";")) {
            int colon = declaration.indexOf(':');
            if (colon < 0) continue;
            String property = declaration.substring(0, colon).strip().toLowerCase(Locale.ROOT);
            String value = declaration.substring(colon + 1).strip();
            if (CSS.contains(property) && value.matches("[#%.,a-zA-Z0-9'\" -]{1,160}")) {
                out.add(property + ": " + value);
            }
        }
        return out.toString();
    }
}
