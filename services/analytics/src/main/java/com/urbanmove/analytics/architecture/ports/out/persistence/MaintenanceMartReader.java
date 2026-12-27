package com.urbanmove.analytics.architecture.ports.out.persistence;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.maintenance.MaintenanceView;

/** Puerto de salida para consultar métricas de mantenimiento y MTTR (`dm_maintenance`). */
public interface MaintenanceMartReader {

    MaintenanceView findMaintenance(
            PeriodType periodType,
            PeriodId period,
            ZoneId zoneId,
            VehicleType vehicleType);
}
