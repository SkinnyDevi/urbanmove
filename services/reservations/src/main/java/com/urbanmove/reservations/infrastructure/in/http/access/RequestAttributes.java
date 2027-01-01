package com.urbanmove.reservations.infrastructure.in.http.access;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.infrastructure.http.context.RequestContext;
import com.urbanmove.reservations.infrastructure.http.context.RequestContextHolder;
import com.urbanmove.reservations.infrastructure.logging.JsonLogEncoder;
import io.javalin.http.Context;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;

/** Quién hace la petición en curso y su `X-Correlation-Id`, que llega también a los logs y a las llamadas salientes. */
public final class RequestAttributes {

    private static final String CORRELATION_HEADER = "X-Correlation-Id";
    private static final String CALLER_ATTR = "caller";
    private static final String CORRELATION_ATTR = "correlationId";
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private RequestAttributes() {
    }

    public static void bindRequestContext(Context ctx, RequestContextHolder requestContextHolder) {
        String correlationId = validOrNew(ctx.header(CORRELATION_HEADER));
        MDC.put(JsonLogEncoder.CORRELATION_ID, correlationId);
        ctx.attribute(CORRELATION_ATTR, correlationId);
        ctx.header(CORRELATION_HEADER, correlationId);
        requestContextHolder.set(new RequestContext(ctx.header("Authorization"), correlationId));
    }

    public static void clearRequestContext(RequestContextHolder requestContextHolder) {
        MDC.remove(JsonLogEncoder.CORRELATION_ID);
        requestContextHolder.clear();
    }

    public static void setCaller(Context ctx, Caller caller) {
        ctx.attribute(CALLER_ATTR, caller);
    }

    public static Caller caller(Context ctx) {
        return Objects.requireNonNull(ctx.attribute(CALLER_ATTR), "Authenticated caller missing");
    }

    public static String correlationId(Context ctx) {
        String id = ctx.attribute(CORRELATION_ATTR);
        return id != null ? id : UUID.randomUUID().toString();
    }

    private static String validOrNew(String header) {
        if (header != null) {
            String trimmed = header.trim();
            if (CANONICAL_UUID.matcher(trimmed).matches()) {
                return UUID.fromString(trimmed).toString();
            }
        }
        return UUID.randomUUID().toString();
    }
}
