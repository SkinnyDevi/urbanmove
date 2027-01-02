package com.urbanmove.identity.infrastructure.in.http.access;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.infrastructure.logging.JsonLogEncoder;
import io.javalin.http.Context;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;

/** Quién hace la petición en curso y su `X-Correlation-Id`, que llega también a los logs. */
public final class RequestAttributes {

    private static final String CORRELATION_HEADER = "X-Correlation-Id";
    private static final String CALLER_ATTR = "caller";
    private static final String CORRELATION_ATTR = "correlationId";
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private RequestAttributes() {
    }

    public static void bindCorrelation(Context ctx) {
        String correlationId = validOrNew(ctx.header(CORRELATION_HEADER));
        MDC.put(JsonLogEncoder.CORRELATION_ID, correlationId);
        ctx.attribute(CORRELATION_ATTR, correlationId);
        ctx.header(CORRELATION_HEADER, correlationId);
    }

    public static void clearCorrelation() {
        MDC.remove(JsonLogEncoder.CORRELATION_ID);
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
