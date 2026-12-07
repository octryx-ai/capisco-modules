package ai.octryx.capisco.modules.mail.oauth;

import ai.octryx.capisco.moduleapi.admin.AdminCaller;
import ai.octryx.capisco.modules.mail.store.ConfigRecords;
import ai.octryx.capisco.modules.mail.store.MailCollections;
import ai.octryx.capisco.modules.mail.support.TestHost;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** The authorisation code flow against a mock authorisation server: PKCE, single-use state, refresh, revocation. */
class OAuthFlowTest {

    HttpServer server;
    String base;
    final List<Map<String, String>> tokenCalls = new CopyOnWriteArrayList<>();
    final List<Map<String, String>> revokeCalls = new CopyOnWriteArrayList<>();
    int issued;
    volatile boolean outage;

    final TestHost host = new TestHost();
    final ConfigRecords connections = new ConfigRecords(host.records, MailCollections.OAUTH, "oauth");
    Instant now = Instant.parse("2026-12-07T10:00:00Z");
    OAuthTokens tokens;
    OAuthFlow flow;
    final AdminCaller admin = new AdminCaller("root", true, "https://capisco.example.test/app");

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", ex -> {
            Map<String, String> form = form(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            tokenCalls.add(form);
            String body;
            int status = 200;
            if ("authorization_code".equals(form.get("grant_type")) && "the-code".equals(form.get("code"))) {
                body = "{\"access_token\":\"access-" + (++issued) + "\",\"refresh_token\":\"refresh-1\",\"expires_in\":120,"
                        + "\"token_type\":\"Bearer\",\"scope\":[\"mail\"]}";
            } else if ("refresh_token".equals(form.get("grant_type")) && "refresh-1".equals(form.get("refresh_token"))) {
                body = "{\"access_token\":\"access-" + (++issued) + "\",\"expires_in\":3600}";
            } else if (outage) {
                status = 503;
                body = "{\"error\":\"temporarily_unavailable\"}";
            } else {
                status = 400;
                body = "{\"error\":\"invalid_grant\"}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.createContext("/revoke", ex -> {
            revokeCalls.add(form(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        host.variables.put("OAUTH_SECRET", "client-secret-value");
        Clock clock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now; }
        };
        TokenHttp http = new TokenHttp(host.network(), Duration.ofSeconds(5));
        tokens = new OAuthTokens(host, connections, http, clock);
        flow = new OAuthFlow(host.records, connections, tokens, http, null, clock);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    String connection() {
        return connections.save(null, Map.of("name", "Test", "provider", "custom", "clientId", "client-1",
                "clientSecret", "${OAUTH_SECRET}", "mailbox", "support@team.test", "authorizeUrl", base + "/authorize",
                "tokenUrl", base + "/token", "revokeUrl", base + "/revoke", "scopes", "mail offline"), null);
    }

    @Test
    @DisplayName("Connect, return with the code, exchange with PKCE; tokens are sealed and the state works once")
    void connect() {
        String id = connection();
        Map<String, String> query = form(URI.create(flow.start(admin, id)).getRawQuery());
        assertEquals("https://capisco.example.test/app/system/messaging/return/mail.oauth-connections",
                query.get("redirect_uri"));
        assertEquals("S256", query.get("code_challenge_method"));
        assertEquals("support@team.test", query.get("login_hint"));

        assertThrows(IllegalArgumentException.class, () -> flow.complete(new AdminCaller("other", true, null),
                Map.of("state", query.get("state"), "code", "the-code")), "bound to the administrator who started it");
        String again = form(URI.create(flow.start(admin, id)).getRawQuery()).get("state");
        assertEquals(id, flow.complete(admin, Map.of("state", again, "code", "the-code")));
        Map<String, String> exchange = tokenCalls.getLast();
        assertEquals("client-secret-value", exchange.get("client_secret"), "the secret comes from its variable");
        assertThrows(IllegalArgumentException.class, () -> flow.complete(admin, Map.of("state", again, "code", "the-code")),
                "a state is used once");

        assertEquals("access-1", tokens.accessToken(id));
        assertFalse(host.records.dump().contains("access-1"), "tokens are stored sealed only");
        assertFalse(host.records.dump().contains("refresh-1"));
    }

    @Test
    @DisplayName("The verifier sent with the code matches the challenge sent to the browser")
    void pkce() {
        String id = connection();
        Map<String, String> query = form(URI.create(flow.start(admin, id)).getRawQuery());
        flow.complete(admin, Map.of("state", query.get("state"), "code", "the-code"));
        assertEquals(query.get("code_challenge"), OAuthFlow.challenge(tokenCalls.getLast().get("code_verifier")));
    }

    @Test
    @DisplayName("An expiring token is renewed; a refused renewal asks for consent; disconnect revokes")
    void refreshAndRevoke() {
        String id = connection();
        Map<String, String> query = form(URI.create(flow.start(admin, id)).getRawQuery());
        flow.complete(admin, Map.of("state", query.get("state"), "code", "the-code"));
        now = now.plusSeconds(100);
        assertEquals("access-2", tokens.accessToken(id), "renewed one minute before it expires");
        assertEquals("refresh_token", tokenCalls.getLast().get("grant_type"));
        assertEquals("access-2", tokens.accessToken(id), "still valid: no new call");

        assertTrue(flow.disconnect(id));
        assertEquals("refresh-1", revokeCalls.getLast().get("token"));
        assertThrows(IllegalStateException.class, () -> tokens.accessToken(id));
    }

    @Test
    @DisplayName("A provider outage keeps the connection and the valid token; only a refused grant asks for consent")
    void outageIsNotRevocation() {
        String id = connection();
        Map<String, String> query = form(URI.create(flow.start(admin, id)).getRawQuery());
        flow.complete(admin, Map.of("state", query.get("state"), "code", "the-code"));
        connections.saveState(id, Map.of("_status", OAuthTokens.CONNECTED, "_access", host.secrets().seal("access-1"),
                "_refresh", host.secrets().seal("other-refresh"), "_expiresAt", now.getEpochSecond() + 30));
        outage = true;
        assertEquals("access-1", tokens.accessToken(id), "the provider is down: the token still valid is used");
        now = now.plusSeconds(60);
        assertThrows(IllegalStateException.class, () -> tokens.accessToken(id));
        assertEquals(OAuthTokens.CONNECTED, connections.require(id).text("_status"), "an outage is not a revocation");
        outage = false;
        assertThrows(IllegalStateException.class, () -> tokens.accessToken(id));
        assertEquals(OAuthTokens.NEEDS_CONSENT, connections.require(id).text("_status"), "invalid_grant needs consent");
    }

    @Test
    @DisplayName("A late return and a provider error are refused; only allowed hosts are called")
    void refusals() {
        String id = connection();
        String state = form(URI.create(flow.start(admin, id)).getRawQuery()).get("state");
        now = now.plus(Duration.ofMinutes(11));
        assertThrows(IllegalArgumentException.class, () -> flow.complete(admin, Map.of("state", state, "code", "the-code")));
        String state2 = form(URI.create(flow.start(admin, id)).getRawQuery()).get("state");
        assertThrows(IllegalArgumentException.class, () -> flow.complete(admin, Map.of("state", state2, "error", "access_denied")));

        String remote = connections.save(null, Map.of("name", "Remote", "provider", "custom", "clientId", "c",
                "authorizeUrl", "https://login.example.test/a", "tokenUrl", "https://169.254.169.254/token"), null);
        String state3 = form(URI.create(flow.start(admin, remote)).getRawQuery()).get("state");
        assertThrows(SecurityException.class, () -> flow.complete(admin, Map.of("state", state3, "code", "x")),
                "the token endpoint goes through the egress policy");
    }

    static Map<String, String> form(String query) {
        Map<String, String> out = new LinkedHashMap<>();
        if (query == null) return out;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }
}
