package ai.octryx.capisco.modules.mail.net;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Collection;
import java.util.Locale;

/**
 * The TLS trust for mail servers: the JVM's trusted authorities, or an operator trust store for an internal
 * authority (PKCS12, or PEM certificates). There is no switch that trusts every certificate.
 */
public final class MailTls {

    private MailTls() {
    }

    public static SSLSocketFactory factory(String trustStore, String password) {
        try {
            TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(trustStore == null || trustStore.isBlank() ? null : load(Path.of(trustStore.strip()), password));
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trust.getTrustManagers(), null);
            return context.getSocketFactory();
        } catch (Exception e) {
            throw new IllegalStateException("The mail trust store cannot be read: " + e.getMessage(), e);
        }
    }

    static KeyStore load(Path path, String password) throws Exception {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".pem") || name.endsWith(".crt")) {
            KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
            store.load(null, null);
            try (InputStream in = Files.newInputStream(path)) {
                Collection<? extends Certificate> certificates = CertificateFactory.getInstance("X.509")
                        .generateCertificates(in);
                int i = 0;
                for (Certificate certificate : certificates) store.setCertificateEntry("mail-" + i++, certificate);
            }
            return store;
        }
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(path)) {
            store.load(in, password == null ? new char[0] : password.toCharArray());
        }
        return store;
    }
}
