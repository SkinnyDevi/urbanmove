package com.urbanmove.incidents.infrastructure.out.maintenance;

import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.ports.out.maintenance.ActiveOrderReply;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import com.urbanmove.incidents.infrastructure.http.HttpReply;
import com.urbanmove.incidents.infrastructure.http.JsonObject;
import java.util.List;
import java.util.Optional;

/** Respuesta de `maintenance` a la búsqueda de la orden activa de un vehículo. */
record ActiveOrderResponse(HttpReply.Received reply) {

    private static final int OK = 200;

    ActiveOrderReply toReply() {
        if (reply.status() != OK) {
            return new FailedResponse(reply).toFailure();
        }
        Optional<List<JsonObject>> orders = JsonObject.parse(reply.body()).flatMap(page -> page.objects("items"));
        return orders.isPresent() ? firstOf(orders.get()) : new MaintenanceFailure.UnreadableReply();
    }

    /** Un vehículo tiene como mucho una orden activa. */
    private static ActiveOrderReply firstOf(List<JsonObject> orders) {
        if (orders.isEmpty()) {
            return new ActiveOrderReply.NoActiveOrder();
        }
        Optional<MaintenanceOrderId> orderId =
                orders.getFirst().value("maintenanceOrderId", MaintenanceOrderId::parse);
        return orderId.isPresent()
                ? new ActiveOrderReply.OrderFound(orderId.get())
                : new MaintenanceFailure.UnreadableReply();
    }
}
