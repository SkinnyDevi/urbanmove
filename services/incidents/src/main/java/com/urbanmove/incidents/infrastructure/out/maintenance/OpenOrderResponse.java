package com.urbanmove.incidents.infrastructure.out.maintenance;

import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import com.urbanmove.incidents.architecture.ports.out.maintenance.OpenOrderReply;
import com.urbanmove.incidents.infrastructure.http.HttpReply;
import com.urbanmove.incidents.infrastructure.http.JsonObject;
import java.util.Optional;

/** Respuesta de `maintenance` a `POST /maintenance-orders`. */
record OpenOrderResponse(HttpReply.Received reply) {

    private static final int CREATED = 201;
    private static final int REPLAYED = 200;
    private static final String ACTIVE_ORDER_EXISTS = "/problems/active-order-exists";

    OpenOrderReply toReply() {
        if (reply.status() == CREATED || reply.status() == REPLAYED) {
            return opened();
        }
        return saysActiveOrderExists() ? activeOrder() : new FailedResponse(reply).toFailure();
    }

    private OpenOrderReply opened() {
        Optional<MaintenanceOrderId> orderId = orderIdIn("maintenanceOrderId");
        return orderId.isPresent()
                ? new OpenOrderReply.OrderOpened(orderId.get())
                : new MaintenanceFailure.UnreadableReply();
    }

    private boolean saysActiveOrderExists() {
        return reply.status() == FailedResponse.CONFLICT
                && new FailedResponse(reply).problemType().filter(ACTIVE_ORDER_EXISTS::equals).isPresent();
    }

    private OpenOrderReply activeOrder() {
        Optional<MaintenanceOrderId> orderId = orderIdIn("existingOrderId");
        return orderId.isPresent()
                ? new OpenOrderReply.ActiveOrder(orderId.get())
                : new OpenOrderReply.ActiveOrderUnidentified();
    }

    private Optional<MaintenanceOrderId> orderIdIn(String field) {
        return JsonObject.parse(reply.body()).flatMap(body -> body.value(field, MaintenanceOrderId::parse));
    }
}
