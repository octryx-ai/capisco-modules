package ai.octryx.capisco.modules.mail.net;

import javax.net.SocketFactory;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.util.List;

/**
 * Plain sockets that connect only to addresses the egress policy approved, whatever name the mail library asks for.
 * A DNS answer that changes after the check (rebinding) cannot lead elsewhere.
 */
public final class PinnedSocketFactory extends SocketFactory {

    private final List<InetAddress> approved;

    public PinnedSocketFactory(List<InetAddress> approved) {
        if (approved == null || approved.isEmpty()) throw new IllegalArgumentException("No approved address");
        this.approved = List.copyOf(approved);
    }

    @Override
    public Socket createSocket() {
        return new PinnedSocket(approved);
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        Socket socket = createSocket();
        socket.connect(new InetSocketAddress(host, port));
        return socket;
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

    /** A socket that replaces the asked address by the approved ones, tried in order. */
    static final class PinnedSocket extends Socket {

        private final List<InetAddress> approved;

        PinnedSocket(List<InetAddress> approved) {
            this.approved = approved;
        }

        @Override
        public void connect(SocketAddress endpoint) throws IOException {
            connect(endpoint, 0);
        }

        @Override
        public void connect(SocketAddress endpoint, int timeout) throws IOException {
            if (!(endpoint instanceof InetSocketAddress asked)) throw new IOException("Unsupported address");
            IOException last = null;
            for (InetAddress address : approved) {
                try {
                    super.connect(new InetSocketAddress(address, asked.getPort()), timeout);
                    return;
                } catch (IOException e) {
                    last = e;
                    if (isClosed()) throw e;
                }
            }
            throw last == null ? new IOException("No approved address") : last;
        }
    }
}
