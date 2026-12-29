package com.urbanmove.incidents.architecture.model.relay;

/** Resultado de un intento de envío a `maintenance`. */
public sealed interface DeliveryResult {

    /** Hay una orden para el vehículo, nueva o ya activa. */
    record OrderObtained(MaintenanceOrderId orderId) implements DeliveryResult {
    }

    /** Fallo que puede resolverse repitiendo el envío. */
    record TransientFailure(RelayError error) implements DeliveryResult {
    }

    /** Fallo que se repetiría en cada envío. */
    record PermanentFailure(RelayError error) implements DeliveryResult {
    }
}
