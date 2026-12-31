package com.urbanmove.incidents.infrastructure.out.availability;

import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.ParseResult;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleType;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog;
import com.urbanmove.incidents.infrastructure.http.CurrentRequest.RequestContext;
import com.urbanmove.incidents.infrastructure.http.JsonObject;
import com.urbanmove.incidents.infrastructure.http.ServiceUrl;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import com.urbanmove.incidents.infrastructure.http.reply.HttpReply;
import com.urbanmove.incidents.infrastructure.http.reply.NoReply;
import com.urbanmove.incidents.infrastructure.http.reply.Received;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Adaptador HTTP que consulta un vehículo con la credencial del usuario y repite los fallos transitorios. */
public final class HttpVehicleCatalog implements VehicleCatalog {

    private static final Logger log = LoggerFactory.getLogger(HttpVehicleCatalog.class);

    private final TimedHttpClient http;
    private final ServiceUrl availability;
    private final LookupRetries retries;
    private final Supplier<RequestContext> currentRequest;

    public HttpVehicleCatalog(
            TimedHttpClient http,
            ServiceUrl availability,
            LookupRetries retries,
            Supplier<RequestContext> currentRequest) {
        this.http = Objects.requireNonNull(http, "http");
        this.availability = Objects.requireNonNull(availability, "availability");
        this.retries = Objects.requireNonNull(retries, "retries");
        this.currentRequest = Objects.requireNonNull(currentRequest, "currentRequest");
    }

    @Override
    public VehicleLookup find(VehicleId vehicleId) {
        HttpRequest request = requestFor(vehicleId);
        Deadline deadline = Deadline.after(retries.totalTime());
        int calls = 1;
        VehicleResponse response = ask(request, calls, deadline);
        while (response.isTransientFailure() && calls < retries.maxCalls() && waitAfter(calls, deadline)) {
            calls++;
            response = ask(request, calls, deadline);
        }
        return response.toLookup();
    }

    private HttpRequest requestFor(VehicleId vehicleId) {
        RequestContext context = currentRequest.get();
        return HttpRequest.newBuilder(availability.at("/availability/vehicles/" + vehicleId.value()))
                .header("Authorization", context.authorization())
                .header("X-Correlation-Id", context.correlationId().toString())
                .GET()
                .build();
    }

    private VehicleResponse ask(HttpRequest request, int call, Deadline deadline) {
        HttpReply reply = http.send(request, deadline.remaining());
        VehicleResponse response = new VehicleResponse(reply);
        if (response.toLookup() instanceof VehicleLookup.Unavailable) {
            log.atWarn()
                    .addKeyValue("call", call)
                    .addKeyValue("maxCalls", retries.maxCalls())
                    .addKeyValue("reply", reply.summary())
                    .log("availability gave no usable reply");
        }
        return response;
    }

    /** Devuelve si la espera cabía en el plazo y se pudo completar. */
    private boolean waitAfter(int failedCall, Deadline deadline) {
        Duration pause = retries.pauseAfter(failedCall);
        if (pause.compareTo(deadline.remaining()) >= 0) {
            return false;
        }
        try {
            Thread.sleep(pause);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Respuesta de `availability` sobre un vehículo; su estado no importa para reportar una incidencia. */
    private record VehicleResponse(HttpReply reply) {

        private static final int OK = 200;
        private static final int NOT_FOUND = 404;

        VehicleLookup toLookup() {
            return switch (reply) {
                case Received(int status, String body) when status == OK -> JsonObject.parse(body)
                        .flatMap(VehicleResponse::vehicleIn)
                        .orElseGet(VehicleLookup.Unavailable::new);
                case Received(int status, String ignored) when status == NOT_FOUND ->
                        new VehicleLookup.NotFound();
                case Received ignored -> new VehicleLookup.Unavailable();
                case NoReply ignored -> new VehicleLookup.Unavailable();
            };
        }

        boolean isTransientFailure() {
            return switch (reply) {
                case NoReply ignored -> true;
                case Received received ->
                        received.isRequestTimeout() || received.isOverload() || received.isServerError();
            };
        }

        private static Optional<VehicleLookup> vehicleIn(JsonObject vehicle) {
            return vehicle.value("vehicleType", VehicleResponse::vehicleType)
                    .flatMap(type -> vehicle.value("zoneId", ZoneId::parse)
                            .map(zoneId -> new VehicleLookup.Found(type, zoneId)));
        }

        private static ParseResult<VehicleType> vehicleType(String raw) {
            for (VehicleType type : VehicleType.values()) {
                if (type.name().equals(raw)) {
                    return new Valid<>(type);
                }
            }
            return new Invalid<>("must be a known vehicle type");
        }
    }

    /** Límite de tiempo de una consulta, sobre un reloj que no retrocede. */
    private record Deadline(long endNanos) {

        static Deadline after(Duration duration) {
            return new Deadline(System.nanoTime() + duration.toNanos());
        }

        Duration remaining() {
            return Duration.ofNanos(endNanos - System.nanoTime());
        }
    }
}
