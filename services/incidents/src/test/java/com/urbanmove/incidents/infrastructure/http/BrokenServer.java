package com.urbanmove.incidents.infrastructure.http;

import com.urbanmove.incidents.infrastructure.http.ServiceUrl;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Servidor que solo envía el principio de cada respuesta y después corta la conexión o se queda callado. */
public final class BrokenServer implements AutoCloseable {

    /** Qué hace después de enviar lo que tenga. */
    public enum Ending {
        CUT,
        SILENCE
    }

    private final ServerSocket socket;
    private final String partialReply;
    private final Ending ending;
    private final Runnable onRequest;
    private final AtomicInteger requests = new AtomicInteger();
    private final Semaphore closedByClient = new Semaphore(0);

    public BrokenServer(String partialReply, Ending ending) {
        this(partialReply, ending, () -> { });
    }

    /** Ejecuta `onRequest` al recibir cada petición, antes de enviar nada. */
    public BrokenServer(String partialReply, Ending ending, Runnable onRequest) {
        this.partialReply = partialReply;
        this.ending = ending;
        this.onRequest = onRequest;
        try {
            socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot start the broken server", failure);
        }
        Thread.ofVirtual().start(this::acceptAll);
    }

    public ServiceUrl url() {
        return new ServiceUrl(URI.create("http://127.0.0.1:" + socket.getLocalPort()));
    }

    public int requests() {
        return requests.get();
    }

    public boolean clientClosed(int connections) throws InterruptedException {
        return closedByClient.tryAcquire(connections, 5, TimeUnit.SECONDS);
    }

    private void acceptAll() {
        while (!socket.isClosed()) {
            try {
                Socket connection = socket.accept();
                Thread.ofVirtual().start(() -> serve(connection));
            } catch (IOException closed) {
                return;
            }
        }
    }

    private void serve(Socket connection) {
        try (connection) {
            readHeaders(connection.getInputStream());
            requests.incrementAndGet();
            onRequest.run();
            connection.getOutputStream().write(partialReply.getBytes(StandardCharsets.UTF_8));
            if (ending == Ending.SILENCE) {
                connection.getInputStream().transferTo(OutputStream.nullOutputStream());
                closedByClient.release();
            }
        } catch (IOException reset) {
            closedByClient.release();
        }
    }

    private static void readHeaders(InputStream input) throws IOException {
        StringBuilder received = new StringBuilder();
        while (received.indexOf("\r\n\r\n") < 0) {
            int next = input.read();
            if (next < 0) {
                throw new IOException("connection closed before the end of the headers");
            }
            received.append((char) next);
        }
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
