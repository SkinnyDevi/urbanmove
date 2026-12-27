package com.urbanmove.analytics.architecture.ports.in.demand;

import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.architecture.model.common.InstantRange;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.demand.DemandGrain;
import com.urbanmove.analytics.architecture.model.demand.DemandView;

/** Puerto de entrada: consultar `dm_demand` por grano, zona, tipo, rango y hotspots. */
public interface GetDemandDataMart {

    Result execute(Query query);

    record Query(
            Caller caller,
            DemandGrain grain,
            ZoneId zoneId,
            VehicleType vehicleType,
            InstantRange range,
            boolean onlyHotspots) {
    }

    sealed interface Result permits Result.Success, Result.Forbidden {

        record Success(DemandView view) implements Result {
        }

        record Forbidden() implements Result {
        }
    }
}
