package ai.octryx.capisco.modules.mail.html;

import ai.octryx.capisco.moduleapi.messaging.FileContent;
import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.modules.mail.send.Placeholders;
import org.jsoup.Jsoup;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class MailBodyRenderer {

    public static final String LOGO_CID = "layout-logo@capisco";
    private static final String MESSAGE_MARKER = "CAPISCOMESSAGESLOT";

    public record Body(String text, String html, String inlineLogoId) {
    }

    private final MessagingHost host;
    private final MailHtmlSanitizer sanitizer;

    public MailBodyRenderer(MessagingHost host, Set<String> imageHosts) {
        this.host = host;
        sanitizer = new MailHtmlSanitizer(imageHosts);
    }

    public String signature(String source, Map<String, String> values) {
        return sanitizer.clean(Placeholders.render(MailText.signature(source), escape(values)).text(), Set.of());
    }

    public Body render(MailLayout layout, String messageHtml, String signatureHtml, Map<String, String> values,
                       boolean preview) {
        FileContent logo = layout.logoAttachment() == null ? null : inlineLogo(layout.workspace(), layout.logoAttachment());
        String src = logo == null ? layout.logoUrl()
                : preview ? RasterImage.dataUrl(logo.mediaType(), logo.content()) : "cid:" + LOGO_CID;
        Map<String, String> slots = escape(values);
        slots.put("message", messageHtml);
        slots.put("signature", signatureHtml.isBlank() ? "" : "<div>--<br>" + signatureHtml + "</div>");
        slots.put("brand.logo", src == null ? "" : "<img src=\"" + MailText.attribute(src)
                + "\" alt=\"\" style=\"display:block;max-width:160px;height:auto;margin-bottom:12px\">");
        slots.put("brand.accent", layout.accent());
        slots.put("brand.footer", MailText.attribute(layout.footer()));
        Set<String> ids = logo != null && !preview ? Set.of(LOGO_CID) : Set.of();
        String html = sanitizer.clean(Placeholders.render(layout.template(), slots).text(), ids);
        String text = MailText.plain(html);
        String inline = ids.isEmpty() || Jsoup.parseBodyFragment(html).select("img[src=cid:" + LOGO_CID + "]").isEmpty()
                ? null : logo.id();
        return new Body(text, html, inline);
    }

    public String plainSignature(String signatureHtml) {
        return MailText.plain(signatureHtml);
    }

    public String plainBlock(String html) {
        return MailText.plain(sanitizer.clean(html, Set.of()));
    }

    public void validateTemplate(String template) {
        String probe = sanitizer.clean(Placeholders.render(template, Map.of("message", MESSAGE_MARKER)).text(), Set.of());
        if (!Jsoup.parseBodyFragment(probe).body().text().contains(MESSAGE_MARKER)) {
            throw new IllegalArgumentException("Place {{message}} in the visible layout body");
        }
    }

    public void validateLogoUrl(String url) {
        if (!sanitizer.allowsRemoteImage(url)) {
            throw new IllegalArgumentException("The logo URL needs HTTPS and an allowed image host");
        }
    }

    public FileContent inlineLogo(long workspace, String id) {
        return host.conversations().attachment(workspace, id)
                .filter(file -> file.mediaType() != null && RasterImage.allowed(file.mediaType(), file.content()))
                .orElseThrow(() -> new IllegalArgumentException("The logo must be an available workspace image up to 64 KiB"));
    }

    private static Map<String, String> escape(Map<String, String> values) {
        Map<String, String> escaped = new LinkedHashMap<>();
        values.forEach((key, value) -> {
            if (value != null) escaped.put(key, MailText.attribute(value));
        });
        return escaped;
    }
}
