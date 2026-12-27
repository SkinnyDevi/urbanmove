package com.urbanmove.relocationengine.architecture.ports.out.idempotency;

import com.urbanmove.relocationengine.architecture.model.common.RelocationStrategyType;
import com.urbanmove.relocationengine.architecture.model.common.VehicleType;
import com.urbanmove.relocationengine.architecture.model.common.ZoneId;

import java.time.Instant;

/** Outbound port enforcing idempotent emission of hotspot proposals per window and strategy. */
public interface EmittedHotspotStore {

    /**
     * Atomically claims emission rights for the given tuple.
     *
     * @return {@code true} if claimed by this invocation, or {@code false} if already emitted
     */
    boolean tryClaim(
            Instant hourStart,
            ZoneId zoneId,
            VehicleType vehicleType,
            RelocationStrategyType strategy,
            String correlationId);
}
