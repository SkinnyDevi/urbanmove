package com.urbanmove.analytics.architecture.ports.out.persistence;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.RelocationStrategy;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.operations.OperationsView;

/** Puerto de salida para consultar métricas de recolocación (`dm_operations`). */
public interface OperationsMartReader {

    OperationsView findOperations(
            PeriodType periodType,
            PeriodId period,
            ZoneId sourceZoneId,
            ZoneId targetZoneId,
            VehicleType vehicleType,
            RelocationStrategy strategy);
}
