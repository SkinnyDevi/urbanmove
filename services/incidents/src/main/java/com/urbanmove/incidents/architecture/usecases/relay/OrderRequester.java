package com.urbanmove.incidents.architecture.usecases.relay;

import com.urbanmove.incidents.architecture.model.incident.MaintenanceOrderRequest;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult.OrderObtained;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult.PermanentFailure;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult.TransientFailure;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.ports.out.maintenance.ActiveOrderReply;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceOrders;
import com.urbanmove.incidents.architecture.ports.out.maintenance.OpenOrderReply;
import java.util.UUID;

/** Pide la orden a `maintenance` e interpreta si la respuesta permite enlazarla, reintentar o abandonar. */
final class OrderRequester {

    private final MaintenanceOrders orders;

    OrderRequester(MaintenanceOrders orders) {
        this.orders = orders;
    }

    DeliveryResult send(MaintenanceOrderRequest request, UUID correlationId) {
        return switch (orders.open(request, correlationId)) {
            case OpenOrderReply.OrderOpened(var orderId) -> new OrderObtained(orderId);
            case OpenOrderReply.ActiveOrder(var orderId) -> new OrderObtained(orderId);
            case OpenOrderReply.ActiveOrderUnidentified ignored ->
                    findActive(request.vehicle().vehicleId(), correlationId);
            case MaintenanceFailure failure -> interpret(failure);
        };
    }

    private DeliveryResult findActive(VehicleId vehicleId, UUID correlationId) {
        return switch (orders.findActive(vehicleId, correlationId)) {
            case ActiveOrderReply.OrderFound(var orderId) -> new OrderObtained(orderId);
            case ActiveOrderReply.NoActiveOrder ignored ->
                    transientFailure("The active maintenance order was closed before it could be identified");
            case MaintenanceFailure failure -> interpret(failure);
        };
    }

    private static DeliveryResult interpret(MaintenanceFailure failure) {
        return switch (failure) {
            case MaintenanceFailure.Overloaded ignored -> transientFailure("maintenance is overloaded");
            case MaintenanceFailure.ServerFailure ignored -> transientFailure("maintenance failed internally");
            case MaintenanceFailure.Unreachable ignored -> transientFailure("maintenance is unreachable");
            case MaintenanceFailure.UnreadableReply ignored ->
                    transientFailure("maintenance sent an unreadable reply");
            case MaintenanceFailure.Refused(var detail) ->
                    new PermanentFailure(new RelayError("maintenance refused the request: " + detail));
        };
    }

    private static DeliveryResult transientFailure(String text) {
        return new TransientFailure(new RelayError(text));
    }
}
