package ai.octryx.capisco.modules.mail.imap;

import ai.octryx.capisco.moduleapi.inbound.AdapterAccount;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.MailSettings;
import ai.octryx.capisco.modules.mail.support.TestCertificates;
import ai.octryx.capisco.modules.mail.support.TestHost;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.net.InetAddress;
import java.nio.file.Files;
import java.security.KeyStore;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * IMAP over TLS against GreenMail with a certificate for {@code localhost}: the chain must be trusted and the name
 * must match; the egress policy is asked first; XOAUTH2 logs in with an OAuth access token.
 */
class ImapTlsGreenMailTest {

    static GreenMail mail;
    static TestCertificates.Made cert;
    static int port;

    @BeforeAll
    static void start() throws Exception {
        Path dir = Files.createTempDirectory("mail-tls");
        cert = TestCertificates.localhost(dir);
        System.setProperty("greenmail.tls.keystore.file", cert.keyStore().toString());
        System.setProperty("greenmail.tls.keystore.password", cert.password());
        System.setProperty("greenmail.tls.key.password", cert.password());
        mail = new GreenMail(new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_IMAPS));
        mail.start();
        port = mail.getImaps().getPort();
        mail.setUser("support@team.test", "support", "s3cret");
        mail.setUser("oauth@team.test", "oauth", "access-token-1");
    }

    @AfterAll
    static void stop() {
        mail.stop();
    }

    static AdapterAccount account(Map<String, String> settings) {
        return new AdapterAccount() {
            @Override public long id() { return 7; }
            @Override public String name() { return "Support"; }
            @Override public String adapterType() { return "imap"; }
            @Override public Long tenantId() { return 1L; }
            @Override public Long workspaceId() { return 5L; }
            @Override public Optional<String> setting(String name) { return Optional.ofNullable(settings.get(name)); }
            @Override public Optional<String> cursor(String key) { return Optional.empty(); }
            @Override public void saveCursor(String key, String value) { }
        };
    }

    MailModule module(boolean trusted) {
        TestHost host = new TestHost();
        MailSettings settings = new MailSettings(25L << 20, 100, 8, 400_000, 50, 4, List.of(), null, 3, null, null,
                null, 30);
        if (trusted) settings = settings.withTrustStore(cert.trustPem().toString(), null);
        return new MailModule(host, settings, Clock.systemUTC());
    }

    Map<String, String> tls(String host) {
        Map<String, String> s = new HashMap<>(Map.of("host", host, "port", String.valueOf(port), "security", "tls",
                "username", "support", "password", "s3cret", "folder", "INBOX"));
        return s;
    }

    @Test
    @DisplayName("Trusted certificate and matching name: the test lists the folders")
    void trustedAndMatching() {
        var check = new ImapAdapter(module(true)).test(account(tls("localhost")));
        assertTrue(check.ok(), check.message());
        assertTrue(check.details().contains("INBOX"));
    }

    @Test
    @DisplayName("A certificate for another name, an untrusted one, or a host the policy refuses never connects")
    void refusals() {
        var untrusted = new ImapAdapter(module(false)).test(account(tls("localhost")));
        assertFalse(untrusted.ok(), "the JVM does not trust the test authority");
        assertTrue(untrusted.message().contains("PKIX"), untrusted.message());
        var blocked = new ImapAdapter(module(true)).test(account(tls("10.1.2.3")));
        assertFalse(blocked.ok());
        assertTrue(blocked.message().contains("policy"), blocked.message());
        Map<String, String> plain = tls("localhost");
        plain.put("security", "none");
        assertTrue(new ImapAdapter(module(true)).test(account(plain)).message().contains("plain-hosts"));
    }

    @Test
    @DisplayName("A trusted certificate that names another host is refused by the host name check")
    void hostNameChecked() throws Exception {
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(cert.keyStore())) {
            keys.load(in, cert.password().toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keys, cert.password().toCharArray());
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), null, null);
        try (SSLServerSocket server = (SSLServerSocket) context.getServerSocketFactory()
                .createServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            var connections = new java.util.concurrent.atomic.AtomicInteger();
            Thread accept = Thread.ofVirtual().start(() -> {
                while (!server.isClosed()) {
                    try (var socket = (SSLSocket) server.accept()) {
                        connections.incrementAndGet();
                        socket.startHandshake();
                    } catch (Exception ignored) {
                        // refused by the client, or the listener closed
                    }
                }
            });
            Map<String, String> settings = tls("127.0.0.1");
            settings.put("port", String.valueOf(server.getLocalPort()));
            var check = new ImapAdapter(module(true)).test(account(settings));
            assertFalse(check.ok());
            assertTrue(check.message().contains("No subject alternative names matching IP address 127.0.0.1"),
                    check.message());
            assertEquals(1, connections.get(), "no second attempt without the checked sockets");
        }
    }

    @Test
    @DisplayName("XOAUTH2 logs in with the access token of an OAuth connection")
    void xoauth2() {
        MailModule module = module(true);
        String connection = module.oauthConnections().save(null, Map.of("name", "Box", "provider", "custom",
                "clientId", "c", "authorizeUrl", "https://login.example.test/a", "tokenUrl", "https://login.example.test/t"),
                null);
        module.tokens().store(connection, Map.of("access_token", "access-token-1", "expires_in", "3600"), "r", "root");
        Map<String, String> settings = tls("localhost");
        settings.put("username", "oauth");
        settings.put("auth", "oauth");
        settings.put("oauthConnection", connection);
        settings.remove("password");
        var check = new ImapAdapter(module).test(account(settings));
        assertTrue(check.ok(), check.message());
    }
}
