package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.infrastructure.http.CorrelationHeader;
import io.javalin.http.HttpStatus;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;

/** Contesta lo que Jetty rechaza antes de llegar a la API: peticiones ilegibles o durante el apagado. */
record ServerErrorHandler() implements Request.Handler {

    @Override
    public boolean handle(Request request, Response response, Callback callback) {
        UUID correlationId = new CorrelationHeader(
                Optional.ofNullable(request.getHeaders().get(CorrelationHeader.NAME))).validOrNew();
        Problem problem = Problem.protocol(HttpStatus.forStatus(response.getStatus()));
        byte[] body = new ProblemBody(problem, pathOf(request), correlationId)
                .toJson()
                .toString()
                .getBytes(StandardCharsets.UTF_8);
        response.getHeaders().put(HttpHeader.CONTENT_TYPE, ProblemBody.CONTENT_TYPE);
        response.getHeaders().put(CorrelationHeader.NAME, correlationId.toString());
        response.write(true, ByteBuffer.wrap(body), callback);
        return true;
    }

    private static Optional<String> pathOf(Request request) {
        try {
            return Optional.ofNullable(request.getHttpURI().getPath()).map(URI::create).map(URI::toString);
        } catch (IllegalArgumentException unreadable) {
            return Optional.empty();
        }
    }
}
