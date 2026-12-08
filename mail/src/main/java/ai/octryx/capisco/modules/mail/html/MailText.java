package ai.octryx.capisco.modules.mail.html;

import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Entities;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeVisitor;

import java.util.Set;

public final class MailText {

    private static final Parser MARKDOWN = Parser.builder().build();
    private static final HtmlRenderer RICH = HtmlRenderer.builder().softbreak("<br>\n").build();
    private static final HtmlRenderer MARKDOWN_ONLY = HtmlRenderer.builder().escapeHtml(true).softbreak("<br>\n").build();
    private static final Set<String> PARAGRAPHS = Set.of("p", "h1", "h2", "h3", "h4", "blockquote", "pre");

    private MailText() {
    }

    public static String signature(String source) {
        return RICH.render(MARKDOWN.parse(source));
    }

    public static String markdown(String source) {
        return MARKDOWN_ONLY.render(MARKDOWN.parse(source));
    }

    public static String literal(String text) {
        return Entities.escape(text).replace("\r\n", "\n").replace('\r', '\n').replace("\n", "<br>");
    }

    public static String attribute(String value) {
        return Entities.escape(value).replace("\"", "&quot;").replace("'", "&#39;");
    }

    /** Preserves line breaks and shows link destinations for readers of the text alternative. */
    public static String plain(String html) {
        var body = Jsoup.parseBodyFragment(html).body();
        StringBuilder text = new StringBuilder();
        body.traverse(new NodeVisitor() {
            @Override
            public void head(Node node, int depth) {
                if (node instanceof TextNode literal) text.append(literal.getWholeText().replaceAll("\\s+", " "));
                if (node.nameIs("br")) text.append('\n');
                if (node.nameIs("li")) text.append("- ");
                if (node.nameIs("img")) text.append(node.attr("alt"));
            }

            @Override
            public void tail(Node node, int depth) {
                if (node instanceof Element element && node.nameIs("a")) {
                    String href = element.attr("href");
                    if (!href.isEmpty() && !href.equals(element.text())) text.append(" (").append(href).append(')');
                }
                if (PARAGRAPHS.contains(node.nodeName())) text.append("\n\n");
                else if (node.nameIs("div") || node.nameIs("li") || node.nameIs("tr") || node.nameIs("hr")) text.append('\n');
                else if (node.nameIs("td") || node.nameIs("th")) text.append(' ');
            }
        });
        return text.toString().replace('\u00a0', ' ').replaceAll(" *\n *", "\n").replaceAll("\n{3,}", "\n\n").strip();
    }
}
