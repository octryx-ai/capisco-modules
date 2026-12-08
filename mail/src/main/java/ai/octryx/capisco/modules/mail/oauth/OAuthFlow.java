package ai.octryx.capisco.modules.mail.oauth;

import ai.octryx.capisco.moduleapi.admin.AdminCaller;
import ai.octryx.capisco.moduleapi.messaging.ModuleRecords;
import ai.octryx.capisco.modules.mail.config.OAuthConnection;
import ai.octryx.capisco.modules.mail.store.ConfigRecords;
import ai.octryx.capisco.modules.mail.store.MailCollections;
import ai.octryx.capisco.modules.mail.store.Values;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The authorisation code flow with PKCE: Connect sends the administrator to the provider, the browser comes back
 * to the messaging return page, and the code is exchanged once. The state is single-use, short-lived and bound to
 * the administrator who started it.
 */
public class OAuthFlow {

    public static final String SECTION = "mail.oauth-connections";
    private static final Duration STATE_LIFETIME = Duration.ofMinutes(10);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ModuleRecords records;
    private final ConfigRecords connections;
    private final OAuthTokens tokens;
    private final TokenHttp http;
    private final String configuredRedirect;
    private final Clock clock;

    public OAuthFlow(ModuleRecords records, ConfigRecords connections, OAuthTokens tokens, TokenHttp http,
                     String configuredRedirect, Clock clock) {
        this.records = records;
        this.connections = connections;
        this.tokens = tokens;
        this.http = http;
        this.configuredRedirect = configuredRedirect;
        this.clock = clock;
    }

    /** The provider address to send the browser to. */
    public String start(AdminCaller caller, String connectionId) {
        OAuthConnection c = OAuthConnection.from(connections.require(connectionId));
        if (c.clientId() == null) throw new IllegalArgumentException("The connection needs a client id");
        OAuthEndpoints endpoints = OAuthEndpoints.of(c);
        String redirect = redirectUri(caller);
        records.purge(MailCollections.OAUTH_STATES, clock.instant().minus(STATE_LIFETIME.multipliedBy(6)));
        String state = random(32);
        String verifier = random(48);
        Map<String, Object> pending = new LinkedHashMap<>();
        pending.put("connection", c.id());
        pending.put("verifier", verifier);
        pending.put("redirect", redirect);
        pending.put("user", caller.username());
        pending.put("expires", clock.instant().plus(STATE_LIFETIME).toString());
        records.put(MailCollections.OAUTH_STATES, state, null, "PENDING", pending);
        Map<String, String> query = new LinkedHashMap<>();
        query.put("response_type", "code");
        query.put("client_id", c.clientId());
        query.put("redirect_uri", redirect);
        query.put("scope", endpoints.scopes());
        query.put("state", state);
        query.put("code_challenge", challenge(verifier));
        query.put("code_challenge_method", "S256");
        if (c.mailbox() != null) query.put("login_hint", c.mailbox());
        if (endpoints.offlinePrompt()) {
            query.put("access_type", "offline");
            query.put("prompt", "consent");
        }
        String separator = endpoints.authorizeUrl().contains("?") ? "&" : "?";
        return endpoints.authorizeUrl() + separator + query.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    /** Finishes the flow with what the provider sent back; returns the connection id. */
    public String complete(AdminCaller caller, Map<String, String> returned) {
        String state = returned.get("state");
        if (state == null || state.isBlank()) throw new IllegalArgumentException("The answer carries no state");
        var pending = records.find(MailCollections.OAUTH_STATES, state)
                .orElseThrow(() -> new IllegalArgumentException("Unknown or used state"));
        records.delete(MailCollections.OAUTH_STATES, state);
        var data = pending.data();
        if (Instant.parse(Values.text(data, "expires")).isBefore(clock.instant())) {
            throw new IllegalArgumentException("The authorisation took too long; connect again");
        }
        if (!caller.username().equals(Values.text(data, "user"))) {
            throw new IllegalArgumentException("The authorisation was started by another user");
        }
        if (returned.get("error") != null) {
            throw new IllegalArgumentException("The provider refused: " + returned.get("error"));
        }
        String code = returned.get("code");
        if (code == null || code.isBlank()) throw new IllegalArgumentException("The answer carries no code");
        String connectionId = Values.text(data, "connection");
        OAuthConnection c = OAuthConnection.from(connections.require(connectionId));
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", Values.text(data, "redirect"));
        form.put("client_id", c.clientId());
        form.put("client_secret", tokens.clientSecret(c));
        form.put("code_verifier", Values.text(data, "verifier"));
        TokenHttp.Answer answer = http.post(OAuthEndpoints.of(c).tokenUrl(), form);
        if (!answer.ok() || answer.fields().get("access_token") == null) {
            throw new IllegalArgumentException("The code exchange was refused ("
                    + answer.fields().getOrDefault("error", "HTTP " + answer.status()) + ")");
        }
        tokens.store(connectionId, answer.fields(), null, caller.username());
        return connectionId;
    }

    /** Revokes at the provider where it offers revocation, and forgets the tokens in any case. */
    public boolean disconnect(String connectionId) {
        OAuthConnection c = OAuthConnection.from(connections.require(connectionId));
        String refresh = tokens.refreshToken(connectionId);
        boolean revoked = false;
        String revokeUrl = OAuthEndpoints.of(c).revokeUrl();
        if (revokeUrl != null && refresh != null) {
            Map<String, String> form = new LinkedHashMap<>();
            form.put("token", refresh);
            form.put("token_type_hint", "refresh_token");
            form.put("client_id", c.clientId());
            form.put("client_secret", tokens.clientSecret(c));
            revoked = http.post(revokeUrl, form).ok();
        }
        tokens.forget(connectionId);
        return revoked;
    }

    String redirectUri(AdminCaller caller) {
        if (configuredRedirect != null) return configuredRedirect;
        if (caller.origin() == null) throw new IllegalArgumentException("Set app.messaging.mail.oauth.redirect-uri");
        return caller.origin() + "/system/messaging/return/" + SECTION;
    }

    static String challenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String random(int bytes) {
        byte[] raw = new byte[bytes];
        RANDOM.nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }
}
