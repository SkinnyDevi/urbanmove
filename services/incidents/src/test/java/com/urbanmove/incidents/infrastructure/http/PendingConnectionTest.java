package com.urbanmove.incidents.infrastructure.http;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Una conexión que no se llegó a establecer tampoco queda abierta después del tiempo máximo. */
class PendingConnectionTest {

    private static final int RETRANSMISSION_MILLIS = 2_500;

    @Test
    void aServerThatAcceptsTooLateReceivesNothing() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            List<SocketChannel> others = fillQueueOf(server);
            URI url = URI.create("http://127.0.0.1:" + server.getLocalPort() + "/");
            TimedHttpClient client = new TimedHttpClient(Duration.ofMillis(200));
            assertInstanceOf(HttpReply.NoReply.class, client.send(HttpRequest.newBuilder(url).build()));
            for (SocketChannel ignored : others) {
                server.accept().close();
            }
            server.setSoTimeout(RETRANSMISSION_MILLIS);
            assertThrows(SocketTimeoutException.class, server::accept);
        }
    }

    /** Conexiones aceptadas por el sistema hasta que la siguiente se queda esperando. */
    private static List<SocketChannel> fillQueueOf(ServerSocket server) throws IOException {
        List<SocketChannel> connected = new ArrayList<>();
        while (true) {
            SocketChannel channel = SocketChannel.open();
            try {
                channel.socket().connect(new InetSocketAddress(server.getInetAddress(), server.getLocalPort()), 200);
                connected.add(channel);
            } catch (SocketTimeoutException full) {
                channel.close();
                return connected;
            }
        }
    }
}
