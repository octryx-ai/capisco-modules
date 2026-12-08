package ai.octryx.capisco.modules.mail.oauth;

import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.modules.mail.config.OAuthConnection;
import ai.octryx.capisco.modules.mail.store.ConfigRecords;
import ai.octryx.capisco.modules.mail.store.Values;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The tokens of OAuth connections, sealed with the host's secret encryption and renewed shortly before they expire.
 * Only a refused grant asks for a new consent; a failing provider keeps the connection and its still valid token.
 */
public class OAuthTokens {

    public static final String CONNECTED = "connected";
    public static final String NEEDS_CONSENT = "needs consent";

    private final MessagingHost host;
    private final ConfigRecords connections;
    private final TokenHttp http;
    private final Clock clock;

    public OAuthTokens(MessagingHost host, ConfigRecords connections, TokenHttp http, Clock clock) {
        this.host = host;
        this.connections = connections;
        this.http = http;
        this.clock = clock;
    }

    /** A valid access token for XOAUTH2; renews it first when it expires within a minute. */
    public synchronized String accessToken(String connectionId) {
        var record = connections.require(connectionId);
        var data = record.data();
        if (!CONNECTED.equals(Values.text(data, "_status"))) {
            throw new IllegalStateException("The OAuth connection " + connectionId + " is not connected");
        }
        long expires = Values.longNumber(data, "_expiresAt", 0);
        String access = open(Values.text(data, "_access"));
        if (access != null && expires > clock.instant().plusSeconds(60).getEpochSecond()) return access;
        String refresh = open(Values.text(data, "_refresh"));
        if (refresh == null) {
            mark(connectionId, NEEDS_CONSENT, "No refresh token");
            throw new IllegalStateException("The OAuth connection needs a new consent");
        }
        OAuthConnection c = OAuthConnection.from(record);
        OAuthEndpoints endpoints = OAuthEndpoints.of(c);
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "refresh_token");
        form.put("refresh_token", refresh);
        form.put("client_id", c.clientId());
        form.put("client_secret", clientSecret(c));
        if (!endpoints.scopes().isBlank()) form.put("scope", endpoints.scopes());
        boolean stillValid = access != null && expires > clock.instant().getEpochSecond();
        TokenHttp.Answer answer;
        try {
            answer = http.post(endpoints.tokenUrl(), form);
        } catch (IllegalStateException e) {
            if (stillValid) return access;
            throw new IllegalStateException("The OAuth renewal failed for now: " + e.getMessage());
        }
        if (!answer.ok() || answer.fields().get("access_token") == null) {
            String error = answer.fields().getOrDefault("error", "HTTP " + answer.status());
            if (!refusedGrant(answer)) {
                if (stillValid) return access;
                throw new IllegalStateException("The OAuth renewal failed for now (" + error + ")");
            }
            mark(connectionId, NEEDS_CONSENT, "Renewal refused: " + error);
            throw new IllegalStateException("The OAuth renewal was refused (" + error + ")");
        }
        store(connectionId, answer.fields(), refresh, Values.text(data, "_connectedBy"));
        return answer.fields().get("access_token");
    }

    /** The provider refused the grant (RFC 6749 5.2): revoked, expired or for another client; retrying cannot help. */
    static boolean refusedGrant(TokenHttp.Answer answer) {
        String error = answer.fields().get("error");
        if (error != null) return error.equals("invalid_grant") || error.equals("invalid_client")
                || error.equals("unauthorized_client");
        return answer.status() == 400 || answer.status() == 401;
    }

    /** Keeps a token answer; a missing refresh token keeps the earlier one (providers rotate only sometimes). */
    public void store(String connectionId, Map<String, String> answer, String previousRefresh, String connectedBy) {
        long lifetime = parse(answer.get("expires_in"), 3600);
        Instant now = clock.instant();
        String refresh = answer.get("refresh_token") != null ? answer.get("refresh_token") : previousRefresh;
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("_status", CONNECTED);
        state.put("_access", host.secrets().seal(answer.get("access_token")));
        if (refresh != null) state.put("_refresh", host.secrets().seal(refresh));
        state.put("_expiresAt", now.getEpochSecond() + lifetime);
        state.put("_connectedBy", connectedBy);
        state.put("_connectedAt", now.toString());
        connections.saveState(connectionId, state);
    }

    /** The refresh token, for revocation. */
    public String refreshToken(String connectionId) {
        return open(Values.text(connections.require(connectionId).data(), "_refresh"));
    }

    public void forget(String connectionId) {
        connections.saveState(connectionId, Map.of("_status", "disconnected"));
    }

    public String clientSecret(OAuthConnection c) {
        if (c.clientSecretReference() == null) return null;
        String value = host.resolveVariables(c.clientSecretReference());
        if (value == null || value.contains("${")) throw new IllegalStateException("The client secret variable is not set");
        return value;
    }

    private void mark(String connectionId, String status, String error) {
        var data = connections.require(connectionId).data();
        Map<String, Object> state = new LinkedHashMap<>();
        data.forEach((k, v) -> {
            if (k.startsWith("_")) state.put(k, v);
        });
        state.put("_status", status);
        state.put("_error", error);
        connections.saveState(connectionId, state);
    }

    private String open(String sealed) {
        return sealed == null ? null : host.secrets().open(sealed).orElse(null);
    }

    private static long parse(String value, long fallback) {
        try {
            return value == null ? fallback : Long.parseLong(value.strip());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
