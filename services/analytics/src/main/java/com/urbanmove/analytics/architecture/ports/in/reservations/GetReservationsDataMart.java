package com.urbanmove.analytics.architecture.ports.in.reservations;

import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.reservations.ReservationsView;

/** Puerto de entrada: consultar métricas de reservas y tasas de expiración (`dm_reservations`). */
public interface GetReservationsDataMart {

    Result execute(Query query);

    record Query(
            Caller caller,
            PeriodType periodType,
            PeriodId period,
            ZoneId zoneId,
            VehicleType vehicleType) {
    }

    sealed interface Result permits Result.Success, Result.Forbidden {

        record Success(ReservationsView view) implements Result {
        }

        record Forbidden() implements Result {
        }
    }
}
