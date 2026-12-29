package com.urbanmove.incidents.infrastructure.http;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

/** Respuesta a unos bytes enviados tal cual, para lo que un cliente HTTP normal no deja enviar. */
public record RawHttp(int status, List<String> headers, String body) {

    private static final int LIMIT_MILLIS = 10_000;

    /** Lee hasta que el servidor cierra, así que `request` debe pedirlo si no es un error que ya cierre. */
    public static RawHttp exchange(int port, String request) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(LIMIT_MILLIS);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
            return parse(new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static RawHttp parse(String reply) {
        String[] parts = reply.split("\r\n\r\n", 2);
        List<String> head = List.of(parts[0].split("\r\n"));
        return new RawHttp(Integer.parseInt(head.getFirst().split(" ")[1]), head.subList(1, head.size()), parts[1]);
    }

    public Optional<String> header(String name) {
        String prefix = name + ": ";
        return headers.stream()
                .filter(line -> line.regionMatches(true, 0, prefix, 0, prefix.length()))
                .map(line -> line.substring(prefix.length()))
                .findFirst();
    }
}
