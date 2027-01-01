package com.urbanmove.reservations.infrastructure.http.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Tests unitarios de RequestContext (redacción del Bearer) y RequestContextHolder. */
final class RequestContextTest {

    @Test
    void requestContextToStringRedactsAuthorizationHeader() {
        RequestContext context = new RequestContext("Bearer secret-jwt-token", "11111111-1111-4111-8111-111111111111");

        String rendered = context.toString();
        assertFalse(rendered.contains("secret-jwt-token"));
        assertTrue(rendered.contains("[REDACTED]"));
        assertTrue(rendered.contains("11111111-1111-4111-8111-111111111111"));
    }

    @Test
    void holderStoresAndClearsContextPerThread() {
        RequestContextHolder holder = new RequestContextHolder();
        RequestContext context = new RequestContext("Bearer abc", "corr-1");

        assertNull(holder.get());
        holder.set(context);
        assertEquals(context, holder.get());
        holder.clear();
        assertNull(holder.get());
    }
}
