package ai.octryx.capisco.modules.mail.send;

import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.modules.mail.html.MailBodyRenderer;
import ai.octryx.capisco.modules.mail.html.MailText;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

public final class BeforeSend {

    public static final String TRIGGER = "mail.before-send";
    private static final System.Logger LOG = System.getLogger(BeforeSend.class.getName());
    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final int MAX_BLOCKS = 8;
    private static final int MAX_VALUE_LENGTH = 4000;

    record Block(String content, boolean markdown) {
        String html() {
            return markdown ? MailText.markdown(content) : "<div>" + MailText.literal(content) + "</div>";
        }

        String plain(MailBodyRenderer renderer) {
            return markdown ? renderer.plainBlock(html()) : content;
        }
    }

    record Changes(List<Block> prepend, List<Block> append, Map<String, String> variables) {
        String html(String message) {
            return join(message, Block::html, "");
        }

        String plain(String message, MailBodyRenderer renderer) {
            return join(message, block -> block.plain(renderer), "\n\n");
        }

        private String join(String message, java.util.function.Function<Block, String> render, String separator) {
            return Stream.of(prepend.stream().map(render), Stream.of(message), append.stream().map(render))
                    .flatMap(s -> s).filter(s -> !s.isBlank()).collect(java.util.stream.Collectors.joining(separator));
        }
    }

    private final MessagingHost host;

    BeforeSend(MessagingHost host) {
        this.host = host;
    }

    Changes run(long workspace, Map<String, Object> input) {
        List<Block> prepend = new ArrayList<>();
        List<Block> append = new ArrayList<>();
        Map<String, String> variables = new LinkedHashMap<>();
        try {
            for (var run : host.triggers().runWorkspaceHook(TRIGGER, workspace, input, TIMEOUT)) {
                Object response = run.get("response");
                if (response == null) continue;
                if (!(response instanceof Map<?, ?> change)) throw invalidResponse();
                blocks(change.get("prepend"), prepend);
                blocks(change.get("append"), append);
                if (prepend.size() + append.size() > MAX_BLOCKS) throw invalidResponse();
                variables(change.get("variables"), variables);
            }
            return new Changes(List.copyOf(prepend), List.copyOf(append), Map.copyOf(variables));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "mail.before-send failed in workspace {0} ({1}); sending original mail",
                    workspace, e.getCause() == null ? e.getClass().getSimpleName()
                            : e.getCause().getClass().getSimpleName());
            return new Changes(List.of(), List.of(), Map.of());
        }
    }

    private static void blocks(Object value, List<Block> target) {
        if (value == null) return;
        if (!(value instanceof List<?> blocks) || blocks.size() > MAX_BLOCKS) throw invalidResponse();
        for (Object raw : blocks) {
            if (!(raw instanceof Map<?, ?> block)
                    || !(block.get("content") instanceof String text) || text.length() > MAX_VALUE_LENGTH) {
                throw invalidResponse();
            }
            Object format = block.get("format");
            if (!"text".equals(format) && !"markdown".equals(format)) throw invalidResponse();
            if (!text.isBlank()) target.add(new Block(text, "markdown".equals(format)));
        }
    }

    private static void variables(Object value, Map<String, String> target) {
        if (value == null) return;
        if (!(value instanceof Map<?, ?> variables) || variables.size() > 24) throw invalidResponse();
        variables.forEach((key, data) -> {
            if (!(key instanceof String name) || !name.matches("[a-zA-Z][a-zA-Z0-9.]{0,54}")
                    || !(data instanceof String text) || text.length() > MAX_VALUE_LENGTH) throw invalidResponse();
            target.put("hook." + name, text);
        });
        if (target.size() > 24) throw invalidResponse();
    }

    private static IllegalArgumentException invalidResponse() {
        return new IllegalArgumentException("Invalid mail.before-send response");
    }
}
