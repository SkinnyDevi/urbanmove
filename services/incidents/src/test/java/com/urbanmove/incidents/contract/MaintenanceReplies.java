package com.urbanmove.incidents.contract;

import static com.urbanmove.incidents.contract.ServiceContract.MAINTENANCE;

import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Respuestas de `maintenance` que cumplen su contrato. */
public interface MaintenanceReplies {

    String ORDERS = "/maintenance-orders";
    String ACTIVE_ORDER_EXISTS = "/problems/active-order-exists";

    static StubReply created(String orderId) {
        return MAINTENANCE.reply("POST", ORDERS, 201, order(orderId));
    }

    static StubReply replayed(String orderId) {
        return MAINTENANCE.reply("POST", ORDERS, 200, order(orderId));
    }

    static StubReply found(String... orderIds) {
        String items = Stream.of(orderIds).map(MaintenanceReplies::order).collect(Collectors.joining(","));
        return MAINTENANCE.reply("GET", ORDERS, 200, "{\"items\": [" + items + "], \"nextCursor\": null}");
    }

    static StubReply activeOrderExists(String existingOrderId) {
        return problem(409, ACTIVE_ORDER_EXISTS, "\"existingOrderId\": \"" + existingOrderId + "\",");
    }

    static StubReply unidentifiedActiveOrder() {
        return problem(409, ACTIVE_ORDER_EXISTS, "");
    }

    static StubReply problem(int status, String type) {
        return problem(status, type, "");
    }

    private static StubReply problem(int status, String type, String extension) {
        return MAINTENANCE.reply("POST", ORDERS, status, """
                {"type": "%s", "title": "Rejected", "status": %d, "detail": "Private detail", %s
                 "instance": "/maintenance-orders", "correlationId": "7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01"}
                """.formatted(type, status, extension));
    }

    private static String order(String orderId) {
        return """
                {"maintenanceOrderId": "%s", "vehicleId": "veh-0042", "vehicleType": "SCOOTER",
                 "reason": "BREAKDOWN", "zoneId": "tafira", "status": "PENDING", "technicianId": null,
                 "workPerformed": [], "createdAt": "2026-11-15T10:30:05Z"}
                """.formatted(orderId);
    }
}
