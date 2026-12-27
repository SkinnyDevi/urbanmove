package com.urbanmove.relocationengine.architecture.ports.out.demand;

import com.urbanmove.relocationengine.architecture.model.demand.DemandSnapshot;

import java.time.Instant;
import java.util.Optional;

/** Outbound port for reading {@code dm_demand} hourly snapshots from the analytics store. */
public interface DemandMartReader {

    /** Returns the demand snapshot for the specified UTC hour start, if present. */
    Optional<DemandSnapshot> findByHourStart(Instant hourStart);

    /** Returns the most recent populated demand snapshot, if any exists. */
    Optional<DemandSnapshot> findLatest();
}
