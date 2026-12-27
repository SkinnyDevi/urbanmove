package com.urbanmove.analytics.architecture.ports.in.fleet;

import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.fleet.FleetView;

/** Puerto de entrada: consultar la distribución actual de flota (`dm_fleet`). */
public interface GetFleetDataMart {

    Result execute(Query query);

    record Query(Caller caller, ZoneId zoneId, VehicleType vehicleType) {
    }

    sealed interface Result permits Result.Success, Result.Forbidden {

        record Success(FleetView view) implements Result {
        }

        record Forbidden() implements Result {
        }
    }
}
