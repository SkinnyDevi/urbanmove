package com.urbanmove.incidents.architecture.ports.out.maintenance;

import com.urbanmove.incidents.architecture.model.incident.MaintenanceOrderRequest;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import java.util.UUID;

/** Puerto de órdenes de `maintenance`; `correlationId` une la llamada con la petición que creó la incidencia. */
public interface MaintenanceOrders {

    OpenOrderReply open(MaintenanceOrderRequest request, UUID correlationId);

    ActiveOrderReply findActive(VehicleId vehicleId, UUID correlationId);
}
