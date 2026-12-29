package com.urbanmove.incidents.architecture.ports.out.maintenance;

import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;

/** Respuesta de `maintenance` al abrir una orden. */
public sealed interface OpenOrderReply permits
        OpenOrderReply.OrderOpened,
        OpenOrderReply.ActiveOrder,
        OpenOrderReply.ActiveOrderUnidentified,
        MaintenanceFailure {

    /** Orden creada, ahora o en un envío anterior con la misma clave. */
    record OrderOpened(MaintenanceOrderId orderId) implements OpenOrderReply {
    }

    /** El vehículo ya tenía esta orden activa. */
    record ActiveOrder(MaintenanceOrderId orderId) implements OpenOrderReply {
    }

    /** El vehículo ya tenía una orden activa, pero la respuesta no dice cuál. */
    record ActiveOrderUnidentified() implements OpenOrderReply {
    }
}
