package ai.octryx.capisco.modules.prometheus;

import ai.octryx.capisco.moduleapi.connector.AuthMode;
import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.connector.ConnectorResponse;
import ai.octryx.capisco.moduleapi.connector.ConnectorTarget;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Test double of the host's side of a target: a base URL, an optional fixed login, plain HTTP. In Capisco the host
 * adds the installation policy, redirects off, time and size limits and the credential handling - none of which is
 * the connector's business, so a plain client is enough to test the connector.
 */
record StandInTarget(String targetRef, String baseUrl, String authorization, List<Map<String, Object>> operations)
        implements ConnectorTarget {

    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    StandInTarget(String baseUrl) {
        this("app-metrics", baseUrl, null, List.of());
    }

    @Override
    public AuthMode authMode() {
        return authorization == null ? AuthMode.NONE : AuthMode.BASIC;
    }

    @Override
    public ConnectorResponse send(String method, String pathAndQuery, byte[] body) {
        return send(method, pathAndQuery, body, authorization);
    }

    @Override
    public ConnectorResponse send(String method, String pathAndQuery, byte[] body, String authorization) {
        var request = HttpRequest.newBuilder(URI.create(baseUrl + pathAndQuery)).timeout(Duration.ofSeconds(3))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
        if (authorization != null && !authorization.isEmpty()) request.header("Authorization", authorization);
        try {
            var response = CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
            return new ConnectorResponse(response.statusCode(), response.headers().firstValue("Content-Type").orElse(""), response.body());
        } catch (IOException e) {
            throw new ConnectorException(ConnectorException.SERVICE_UNAVAILABLE, "unavailable", "The target cannot be reached");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConnectorException(ConnectorException.SERVICE_UNAVAILABLE, "unavailable", "Interrupted");
        }
    }
}
