package com.urbanmove.analytics.architecture.ports.in.operations;

import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.RelocationStrategy;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.operations.OperationsView;

/** Puerto de entrada: consultar métricas operacionales de recolocación (`dm_operations`). */
public interface GetOperationsDataMart {

    Result execute(Query query);

    record Query(
            Caller caller,
            PeriodType periodType,
            PeriodId period,
            ZoneId sourceZoneId,
            ZoneId targetZoneId,
            VehicleType vehicleType,
            RelocationStrategy strategy) {
    }

    sealed interface Result permits Result.Success, Result.Forbidden {

        record Success(OperationsView view) implements Result {
        }

        record Forbidden() implements Result {
        }
    }
}
