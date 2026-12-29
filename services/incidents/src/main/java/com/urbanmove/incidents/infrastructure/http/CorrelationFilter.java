package com.urbanmove.incidents.infrastructure.http;

import com.urbanmove.incidents.infrastructure.logging.CorrelationScope;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Da un correlationId a cada petición y deja limpio su hilo al terminar, también tras un error. */
public final class CorrelationFilter extends HttpFilter {

    private static final String ATTRIBUTE = CorrelationFilter.class.getName();

    private final transient CurrentRequest currentRequest;

    public CorrelationFilter(CurrentRequest currentRequest) {
        this.currentRequest = Objects.requireNonNull(currentRequest, "currentRequest");
    }

    public static UUID correlationIdOf(HttpServletRequest request) {
        return (UUID) request.getAttribute(ATTRIBUTE);
    }

    @Override
    protected void doFilter(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        UUID correlationId =
                new CorrelationHeader(Optional.ofNullable(request.getHeader(CorrelationHeader.NAME))).validOrNew();
        request.setAttribute(ATTRIBUTE, correlationId);
        response.setHeader(CorrelationHeader.NAME, correlationId.toString());
        try (CorrelationScope ignored = CorrelationScope.open(correlationId)) {
            chain.doFilter(request, response);
        } finally {
            currentRequest.end();
        }
    }
}
