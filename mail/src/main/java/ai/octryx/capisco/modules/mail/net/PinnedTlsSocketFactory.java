package ai.octryx.capisco.modules.mail.net;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;

/**
 * TLS over pinned sockets. The mail library connects the unconnected plain socket from {@link #createSocket()} and
 * then wraps it here; the certificate chain and the server's host name are always checked.
 */
public final class PinnedTlsSocketFactory extends SSLSocketFactory {

    private final PinnedSocketFactory plain;
    private final SSLSocketFactory tls;

    public PinnedTlsSocketFactory(List<InetAddress> approved, SSLSocketFactory tls) {
        this.plain = new PinnedSocketFactory(approved);
        this.tls = tls;
    }

    @Override
    public Socket createSocket() {
        return plain.createSocket();
    }

    @Override
    public Socket createSocket(Socket socket, String host, int port, boolean autoClose) throws IOException {
        SSLSocket wrapped = (SSLSocket) tls.createSocket(socket, host, port, autoClose);
        SSLParameters parameters = wrapped.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        wrapped.setSSLParameters(parameters);
        return wrapped;
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        Socket socket = plain.createSocket();
        socket.connect(new InetSocketAddress(host, port));
        return createSocket(socket, host, port, true);
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
        return createSocket(host, port);
    }

    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
        return createSocket(host.getHostAddress(), port);
    }

    @Override
    public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
        return createSocket(address, port);
    }

    @Override
    public String[] getDefaultCipherSuites() {
        return tls.getDefaultCipherSuites();
    }

    @Override
    public String[] getSupportedCipherSuites() {
        return tls.getSupportedCipherSuites();
    }
}
