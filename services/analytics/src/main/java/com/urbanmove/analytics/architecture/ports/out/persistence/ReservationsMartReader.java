package com.urbanmove.analytics.architecture.ports.out.persistence;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.reservations.ReservationsView;

/** Puerto de salida para consultar métricas de reservas (`dm_reservations`). */
public interface ReservationsMartReader {

    ReservationsView findReservations(
            PeriodType periodType,
            PeriodId period,
            ZoneId zoneId,
            VehicleType vehicleType);
}
