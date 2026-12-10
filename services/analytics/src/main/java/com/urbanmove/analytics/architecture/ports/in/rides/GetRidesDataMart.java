package com.urbanmove.analytics.architecture.ports.in.rides;

import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.TimeSlotLabel;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.rides.RidesView;

/** Puerto de entrada: consultar matriz origen-destino y métricas de viajes (`dm_rides`). */
public interface GetRidesDataMart {

    Result execute(Query query);

    record Query(
            Caller caller,
            PeriodType periodType,
            PeriodId period,
            ZoneId originZoneId,
            ZoneId destinationZoneId,
            VehicleType vehicleType,
            TimeSlotLabel timeSlot) {
    }

    sealed interface Result permits Result.Success, Result.Forbidden {

        record Success(RidesView view) implements Result {
        }

        record Forbidden() implements Result {
        }
    }
}
