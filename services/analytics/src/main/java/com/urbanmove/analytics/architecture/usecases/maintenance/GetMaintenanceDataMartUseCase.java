package com.urbanmove.analytics.architecture.usecases.maintenance;

import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.ports.in.maintenance.GetMaintenanceDataMart;
import com.urbanmove.analytics.architecture.ports.out.persistence.MaintenanceMartReader;
import java.util.Objects;

/** Caso de uso: consultar el Data Mart `dm_maintenance`. */
public final class GetMaintenanceDataMartUseCase implements GetMaintenanceDataMart {

    private final MaintenanceMartReader maintenanceMartReader;

    public GetMaintenanceDataMartUseCase(MaintenanceMartReader maintenanceMartReader) {
        this.maintenanceMartReader = Objects.requireNonNull(maintenanceMartReader, "maintenanceMartReader");
    }

    @Override
    public Result execute(Query query) {
        if (query.caller() == null
                || (!query.caller().hasRole(Role.MAINTENANCE) && !query.caller().hasRole(Role.ADMIN))) {
            return new Result.Forbidden();
        }
        PeriodType periodType = query.periodType() != null ? query.periodType() : PeriodType.DAY;
        return new Result.Success(maintenanceMartReader.findMaintenance(
                periodType,
                query.period(),
                query.zoneId(),
                query.vehicleType()));
    }
}
