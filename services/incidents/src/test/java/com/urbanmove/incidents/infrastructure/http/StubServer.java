package com.urbanmove.incidents.infrastructure.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/** Servidor HTTP local que apunta cada petición y contesta lo que decide el test. */
public final class StubServer implements AutoCloseable {

    private final HttpServer server;
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final Function<ReceivedRequest, StubReply> replies;
    private final List<ReceivedRequest> requests = new CopyOnWriteArrayList<>();

    public StubServer(Function<ReceivedRequest, StubReply> replies) {
        this.replies = replies;
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot start the stub server", failure);
        }
        server.setExecutor(threads);
        server.createContext("/", this::answer);
        server.start();
    }

    public List<ReceivedRequest> requests() {
        return requests;
    }

    public ServiceUrl url() {
        return new ServiceUrl(URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
    }

    private void answer(HttpExchange exchange) throws IOException {
        try (exchange) {
            ReceivedRequest request = ReceivedRequest.from(exchange);
            requests.add(request);
            StubReply reply = replies.apply(request);
            byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
            reply.headers().forEach(exchange.getResponseHeaders()::set);
            exchange.sendResponseHeaders(reply.status(), body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
        }
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }

    /** Respuesta que da un servidor de prueba. */
    public record StubReply(int status, Map<String, String> headers, String body) {

        public static StubReply of(int status, String body) {
            return new StubReply(status, Map.of(), body);
        }
    }

    /** Petición tal como llegó a un servidor de prueba. */
    public record ReceivedRequest(String method, URI uri, Map<String, List<String>> headers, String body) {

        static ReceivedRequest from(HttpExchange exchange) throws IOException {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            return new ReceivedRequest(
                    exchange.getRequestMethod(), exchange.getRequestURI(), exchange.getRequestHeaders(), body);
        }

        public List<String> header(String name) {
            return headers.getOrDefault(name, List.of());
        }
    }
}
