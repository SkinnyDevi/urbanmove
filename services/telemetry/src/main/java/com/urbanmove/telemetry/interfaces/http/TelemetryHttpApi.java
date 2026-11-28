package com.urbanmove.telemetry.interfaces.http;

import static com.urbanmove.telemetry.interfaces.http.Role.ADMIN;
import static com.urbanmove.telemetry.interfaces.http.Role.MAINTENANCE;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.json.JavalinJackson;

/** Servidor HTTP del servicio: rutas de telemetry.yaml con sus roles, correlationId y errores RFC 7807. */
public final class TelemetryHttpApi {

    private TelemetryHttpApi() {
    }

    public static Javalin create(ObjectMapper json, JwtVerifier jwt, HealthCheckHandler health,
                                 TelemetryHandlers telemetry) {
        return Javalin.create(config -> {
            config.jsonMapper(new JavalinJackson(json, false));
            config.http.prefer405over404 = true;
            config.startup.showJavalinBanner = false;

            config.routes.before(RequestContext::assignCorrelationId);
            config.routes.beforeMatched(ctx -> RequestContext.authorize(ctx, jwt));
            config.routes.after(RequestContext::clear);

            config.routes.get("/health", health);
            config.routes.post("/telemetry/readings", telemetry::ingestReadings, ADMIN);
            config.routes.get("/telemetry/vehicles", telemetry::listVehicles, MAINTENANCE, ADMIN);
            config.routes.get("/telemetry/vehicles/{vehicleId}", telemetry::getVehicle, MAINTENANCE, ADMIN);

            ProblemHandlers.register(config.routes);
        });
    }
}
