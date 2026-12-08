package ai.octryx.capisco.modules.mail.oauth;

import ai.octryx.capisco.moduleapi.messaging.NetworkAccess;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Form posts to an authorisation server, approved by the egress policy first. No redirects are followed and the
 * answer is limited in size; error answers are reported without the request's secrets.
 */
public class TokenHttp {

    /** A server answer: status and the flat JSON fields. */
    public record Answer(int status, Map<String, String> fields) {
        public boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    private static final int MAX_BODY = 64 * 1024;

    private final NetworkAccess network;
    private final HttpClient client;

    public TokenHttp(NetworkAccess network, Duration timeout) {
        this.network = network;
        this.client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(timeout).build();
    }

    public Answer post(String url, Map<String, String> form) {
        network.approveUrl(url);
        String body = form.entrySet().stream().filter(e -> e.getValue() != null)
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue())).collect(Collectors.joining("&"));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/x-www-form-urlencoded").header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        try {
            HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            byte[] raw = response.body();
            if (raw.length > MAX_BODY) throw new IllegalStateException("The authorisation server answered too much");
            String text = new String(raw, StandardCharsets.UTF_8);
            Map<String, String> fields;
            try {
                fields = text.isBlank() ? Map.of() : FlatJson.parse(text);
            } catch (RuntimeException e) {
                fields = Map.of();
            }
            return new Answer(response.statusCode(), fields);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("The authorisation server cannot be reached: " + e.getMessage());
        }
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
