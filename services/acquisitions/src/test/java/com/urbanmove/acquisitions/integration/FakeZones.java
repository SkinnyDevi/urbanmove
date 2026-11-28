package com.urbanmove.acquisitions.integration;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** Servidor HTTP que imita a zones: conoce unas zonas, puede «caerse» y guarda las cabeceras recibidas. */
public final class FakeZones implements AutoCloseable {
    private final HttpServer server;
    private final Set<String> zones = Set.of("tafira", "triana", "las-canteras");
    private final List<String> authorizations = Collections.synchronizedList(new ArrayList<>());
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
            } else if (path.equals("/health")) {
                status = 200;
            } else {
                authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
                status = zones.contains(path.substring(path.lastIndexOf('/') + 1)) ? 200 : 404;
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

    public List<String> authorizations() {
        return List.copyOf(authorizations);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
