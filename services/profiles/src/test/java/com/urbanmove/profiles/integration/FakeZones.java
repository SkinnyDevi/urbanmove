package com.urbanmove.profiles.integration;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** Servidor HTTP local que imita a zones: conoce zonas válidas, simula caídas y registra cabeceras recibidas. */
public final class FakeZones implements AutoCloseable {

    /** Petición recibida contra /zones/{zoneId} con sus cabeceras propagadas. */
    public record ZoneLookup(String path, String authorization, String correlationId) {
    }

    private final HttpServer server;
    private final Set<String> zones = Set.of("tafira", "triana", "las-canteras");
    private final List<ZoneLookup> lookups = Collections.synchronizedList(new ArrayList<>());
    private volatile boolean down;

    public FakeZones() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int status;
            if (down) {
                status = 503;
            } else if ("/health".equals(path)) {
                status = 200;
            } else {
                lookups.add(new ZoneLookup(
                        path,
                        exchange.getRequestHeaders().getFirst("Authorization"),
                        exchange.getRequestHeaders().getFirst("X-Correlation-Id")));
                String zoneId = path.substring(path.lastIndexOf('/') + 1);
                status = zones.contains(zoneId) ? 200 : 404;
            }
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
    }

    public URI url() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    public void down(boolean value) {
        down = value;
    }

    public List<ZoneLookup> lookups() {
        return List.copyOf(lookups);
    }

    public void clearLookups() {
        lookups.clear();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
