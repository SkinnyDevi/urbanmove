package com.urbanmove.analytics.architecture.ports.out.persistence;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.TimeSlotLabel;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.rides.RidesView;

/** Puerto de salida para consultar métricas de viajes origen-destino (`dm_rides`). */
public interface RidesMartReader {

    RidesView findRides(
            PeriodType periodType,
            PeriodId period,
            ZoneId originZoneId,
            ZoneId destinationZoneId,
            VehicleType vehicleType,
            TimeSlotLabel timeSlot);
}
