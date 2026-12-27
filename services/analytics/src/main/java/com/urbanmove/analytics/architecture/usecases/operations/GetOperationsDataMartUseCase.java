package com.urbanmove.analytics.architecture.usecases.operations;

import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.ports.in.operations.GetOperationsDataMart;
import com.urbanmove.analytics.architecture.ports.out.persistence.OperationsMartReader;
import java.util.Objects;

/** Caso de uso: consultar el Data Mart `dm_operations`. */
public final class GetOperationsDataMartUseCase implements GetOperationsDataMart {

    private final OperationsMartReader operationsMartReader;

    public GetOperationsDataMartUseCase(OperationsMartReader operationsMartReader) {
        this.operationsMartReader = Objects.requireNonNull(operationsMartReader, "operationsMartReader");
    }

    @Override
    public Result execute(Query query) {
        if (query.caller() == null
                || (!query.caller().hasRole(Role.MAINTENANCE) && !query.caller().hasRole(Role.ADMIN))) {
            return new Result.Forbidden();
        }
        PeriodType periodType = query.periodType() != null ? query.periodType() : PeriodType.DAY;
        return new Result.Success(operationsMartReader.findOperations(
                periodType,
                query.period(),
                query.sourceZoneId(),
                query.targetZoneId(),
                query.vehicleType(),
                query.strategy()));
    }
}
