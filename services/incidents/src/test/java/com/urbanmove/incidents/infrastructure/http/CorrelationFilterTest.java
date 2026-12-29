package com.urbanmove.incidents.infrastructure.http;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** El hilo queda limpio aunque la excepción atraviese también el servidor de la API. */
class CorrelationFilterTest {

    private final CurrentRequest currentRequest = new CurrentRequest();

    @Test
    void anExceptionThatNobodyHandlesLeavesTheThreadClean() {
        FilterChain broken = (request, response) -> {
            currentRequest.begin(new RequestContext("Bearer user-token", CORRELATION_ID));
            assertNotNull(MDC.get("correlationId"));
            throw new ServletException("broken");
        };
        CorrelationFilter filter = new CorrelationFilter(currentRequest);
        ServletException thrown = assertThrows(ServletException.class, () -> filter.doFilter(
                emptyOf(HttpServletRequest.class), emptyOf(HttpServletResponse.class), broken));
        assertEquals("broken", thrown.getMessage());
        assertThrows(IllegalStateException.class, currentRequest::get);
        assertNull(MDC.get("correlationId"));
    }

    /** Sin cabeceras ni atributos, y sin guardar nada. */
    private static <T> T emptyOf(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(
                type.getClassLoader(), new Class<?>[] {type}, (proxy, method, arguments) -> null));
    }
}
