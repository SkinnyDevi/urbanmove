package com.urbanmove.acquisitions.interfaces.http;

import static com.urbanmove.acquisitions.interfaces.http.Role.ADMIN;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.json.JavalinJackson;

/** Servidor HTTP del servicio: rutas de acquisitions.yaml con sus roles, correlationId y errores RFC 7807. */
public final class AcquisitionsHttpApi {

    private AcquisitionsHttpApi() {
    }

    public static Javalin create(ObjectMapper json, JwtVerifier jwt, HealthCheckHandler health,
                                 AcquisitionHandlers acquisitions) {
        return Javalin.create(config -> {
            config.jsonMapper(new JavalinJackson(json, false));
            config.http.prefer405over404 = true;
            config.startup.showJavalinBanner = false;

            config.routes.before(RequestContext::assignCorrelationId);
            config.routes.beforeMatched(ctx -> RequestContext.authorize(ctx, jwt));
            config.routes.after(RequestContext::clear);

            config.routes.get("/health", health);
            config.routes.post("/acquisitions", acquisitions::registerAcquisition, ADMIN);
            config.routes.get("/acquisitions", acquisitions::listAcquisitions, ADMIN);
            config.routes.get("/acquisitions/{acquisitionId}", acquisitions::getAcquisition, ADMIN);

            ProblemHandlers.register(config.routes);
        });
    }
}
