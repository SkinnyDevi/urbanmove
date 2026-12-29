package com.urbanmove.incidents.architecture.ports.out.maintenance;

import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;

/** Respuesta de `maintenance` al buscar la orden activa de un vehículo. */
public sealed interface ActiveOrderReply permits
        ActiveOrderReply.OrderFound, ActiveOrderReply.NoActiveOrder, MaintenanceFailure {

    /** Orden activa del vehículo. */
    record OrderFound(MaintenanceOrderId orderId) implements ActiveOrderReply {
    }

    /** El vehículo no tiene ninguna orden activa. */
    record NoActiveOrder() implements ActiveOrderReply {
    }
}
