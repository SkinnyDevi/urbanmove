package com.urbanmove.incidents.infrastructure.out.maintenance;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.urbanmove.incidents.architecture.model.incident.MaintenanceOrderRequest;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.ports.out.maintenance.ActiveOrderReply;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceOrders;
import com.urbanmove.incidents.architecture.ports.out.maintenance.OpenOrderReply;
import com.urbanmove.incidents.infrastructure.http.ServiceUrl;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import com.urbanmove.incidents.infrastructure.http.reply.HttpReply;
import com.urbanmove.incidents.infrastructure.http.reply.NoReply;
import com.urbanmove.incidents.infrastructure.http.reply.Received;
import com.urbanmove.incidents.infrastructure.logging.CorrelationScope;
import com.urbanmove.incidents.infrastructure.security.ServiceTokenIssuer;
import java.net.http.HttpRequest;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Adaptador HTTP que abre y busca órdenes con una sola llamada y la identidad del servicio. */
public final class HttpMaintenanceOrders implements MaintenanceOrders {

    private static final Logger log = LoggerFactory.getLogger(HttpMaintenanceOrders.class);
    private static final String ORDERS = "/maintenance-orders";
    private static final String ACTIVE_STATUSES = "PENDING,WITHDRAWN,CHARGING,REPAIRING,READY_FOR_SERVICE";

    private final TimedHttpClient http;
    private final ServiceUrl maintenance;
    private final ServiceTokenIssuer tokens;

    public HttpMaintenanceOrders(TimedHttpClient http, ServiceUrl maintenance, ServiceTokenIssuer tokens) {
        this.http = Objects.requireNonNull(http, "http");
        this.maintenance = Objects.requireNonNull(maintenance, "maintenance");
        this.tokens = Objects.requireNonNull(tokens, "tokens");
    }

    @Override
    public OpenOrderReply open(MaintenanceOrderRequest request, UUID correlationId) {
        HttpRequest post = requestTo(ORDERS, correlationId)
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", request.idempotencyKey().toString())
                .POST(HttpRequest.BodyPublishers.ofString(OpenOrderBody.of(request).toJson()))
                .build();
        return call("open", post, correlationId, HttpMaintenanceOrders::toOpenOrderReply);
    }

    @Override
    public ActiveOrderReply findActive(VehicleId vehicleId, UUID correlationId) {
        String search = ORDERS + "?vehicleId=" + vehicleId.value() + "&status=" + ACTIVE_STATUSES;
        HttpRequest get = requestTo(search, correlationId).GET().build();
        return call("findActive", get, correlationId, HttpMaintenanceOrders::toActiveOrderReply);
    }

    private HttpRequest.Builder requestTo(String pathAndQuery, UUID correlationId) {
        return HttpRequest.newBuilder(maintenance.at(pathAndQuery))
                .header("Authorization", "Bearer " + tokens.issue())
                .header("X-Correlation-Id", correlationId.toString());
    }

    /** Llama una vez y, si la respuesta significa un fallo, deja constancia de su causa. */
    private <R> R call(String operation, HttpRequest request, UUID correlationId, Function<HttpReply, R> translation) {
        HttpReply reply = http.send(request);
        R meaning = translation.apply(reply);
        if (meaning instanceof MaintenanceFailure) {
            warn(operation, reply, correlationId);
        }
        return meaning;
    }

    private static OpenOrderReply toOpenOrderReply(HttpReply reply) {
        return switch (reply) {
            case Received received -> new MaintenanceReply(received).toOpenOrderReply();
            case NoReply ignored -> new MaintenanceFailure.Unreachable();
        };
    }

    private static ActiveOrderReply toActiveOrderReply(HttpReply reply) {
        return switch (reply) {
            case Received received -> new MaintenanceReply(received).toActiveOrderReply();
            case NoReply ignored -> new MaintenanceFailure.Unreachable();
        };
    }

    private static void warn(String operation, HttpReply reply, UUID correlationId) {
        try (CorrelationScope ignored = CorrelationScope.open(correlationId)) {
            log.atWarn()
                    .addKeyValue("operation", operation)
                    .addKeyValue("reply", reply.summary())
                    .log("maintenance call failed");
        }
    }

    /** Cuerpo `OpenOrderRequest` de `maintenance`, con los nombres de campo de su contrato. */
    private record OpenOrderBody(String vehicleId, String vehicleType, String reason, String zoneId, String notes) {

        private static final ObjectWriter WRITER = JsonMapper.builder().build().writer();

        static OpenOrderBody of(MaintenanceOrderRequest request) {
            return new OpenOrderBody(
                    request.vehicle().vehicleId().value(),
                    request.vehicle().type().name(),
                    request.reason().name(),
                    request.vehicle().zoneId().value(),
                    request.notes());
        }

        String toJson() {
            try {
                return WRITER.writeValueAsString(this);
            } catch (JsonProcessingException failure) {
                throw new IllegalStateException("Cannot write the maintenance order request", failure);
            }
        }
    }
}
