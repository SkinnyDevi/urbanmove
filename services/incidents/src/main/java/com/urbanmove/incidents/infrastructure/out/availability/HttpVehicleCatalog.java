package com.urbanmove.incidents.infrastructure.out.availability;

import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog;
import com.urbanmove.incidents.infrastructure.http.HttpReply;
import com.urbanmove.incidents.infrastructure.http.RequestContext;
import com.urbanmove.incidents.infrastructure.http.ServiceUrl;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Objects;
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
}
