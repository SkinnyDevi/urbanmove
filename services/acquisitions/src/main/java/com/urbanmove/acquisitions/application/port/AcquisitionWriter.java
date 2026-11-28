package com.urbanmove.acquisitions.application.port;

import com.urbanmove.acquisitions.domain.Acquisition;
import java.util.List;

/** Guarda la compra, su clave de idempotencia y sus VehiclePurchased pendientes en una sola transacción. */
public interface AcquisitionWriter {
    void create(Acquisition acquisition, IdempotencyRecord idempotency, List<OutgoingEvent> events);
}
