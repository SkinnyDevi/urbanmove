package com.urbanmove.analytics.architecture.ports.in.maintenance;

import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.maintenance.MaintenanceView;

/** Puerto de entrada: consultar métricas de mantenimiento y MTTR (`dm_maintenance`). */
public interface GetMaintenanceDataMart {

    Result execute(Query query);

    record Query(
            Caller caller,
            PeriodType periodType,
            PeriodId period,
            ZoneId zoneId,
            VehicleType vehicleType) {
    }

    sealed interface Result permits Result.Success, Result.Forbidden {

        record Success(MaintenanceView view) implements Result {
        }

        record Forbidden() implements Result {
        }
    }
}
