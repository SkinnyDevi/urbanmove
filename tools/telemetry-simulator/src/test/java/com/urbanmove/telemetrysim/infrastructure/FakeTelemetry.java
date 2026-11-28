package com.urbanmove.telemetrysim.infrastructure;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Servidor HTTP que imita a telemetry: responde APPLIED a cada lectura y guarda lo que recibe. */
public final class FakeTelemetry implements AutoCloseable {
    public record Request(String method, String path, String authorization, String body) {
    }

    private final HttpServer server;
    private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger failuresToSimulate = new AtomicInteger();
    private volatile String vehiclesPage = "{\"items\":[],\"nextCursor\":null}";

    public FakeTelemetry() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/telemetry", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                    exchange.getRequestHeaders().getFirst("Authorization"), body));
            int status = 200;
            String answer;
            if (failuresToSimulate.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                status = 503;
                answer = "";
            } else if (exchange.getRequestMethod().equals("POST")) {
                int count = body.split("\"vehicleId\"", -1).length - 1;
                answer = "{\"results\":[" + String.join(",", Collections.nCopies(count,
                        "{\"vehicleId\":\"veh-1\",\"recordedAt\":\"2026-11-20T10:00:00Z\",\"outcome\":\"APPLIED\"}"))
                        + "]}";
            } else {
                answer = vehiclesPage;
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                exchange.getResponseBody().write(bytes);
            }
            exchange.close();
        });
        server.start();
    }

    public URI url() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    public List<Request> requests() {
        return List.copyOf(requests);
    }

    public void failNext(int times) {
        failuresToSimulate.set(times);
    }

    public void answerVehicles(String page) {
        vehiclesPage = page;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
