package ai.octryx.capisco.modules.mail.support;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A throw-away TLS certificate for the local test mail server, made with the JDK's keytool at test time, so no key
 * is ever stored in the repository. The certificate names {@code localhost} only, not 127.0.0.1.
 */
public final class TestCertificates {

    public record Made(Path keyStore, String password, Path trustPem) {
    }

    private TestCertificates() {
    }

    public static Made localhost(Path dir) throws Exception {
        Path store = dir.resolve("server.p12");
        Path pem = dir.resolve("trust.pem");
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        run(List.of(keytool, "-genkeypair", "-alias", "mail", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-storetype", "PKCS12", "-keystore",
                store.toString(), "-storepass", "changeit", "-keypass", "changeit"));
        run(List.of(keytool, "-exportcert", "-rfc", "-alias", "mail", "-keystore", store.toString(), "-storepass",
                "changeit", "-file", pem.toString()));
        return new Made(store, "changeit", pem);
    }

    private static void run(List<String> command) throws Exception {
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0) throw new IllegalStateException("keytool: " + out);
        if (!Files.exists(Path.of(command.get(command.indexOf(command.contains("-file") ? "-file" : "-keystore") + 1)))) {
            throw new IllegalStateException("keytool wrote nothing");
        }
    }
}
