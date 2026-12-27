package com.urbanmove.analytics.architecture.usecases.fleet;

import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.ports.in.fleet.GetFleetDataMart;
import com.urbanmove.analytics.architecture.ports.out.persistence.FleetMartReader;
import java.util.Objects;

/** Caso de uso: consultar el Data Mart `dm_fleet`. */
public final class GetFleetDataMartUseCase implements GetFleetDataMart {

    private final FleetMartReader fleetMartReader;

    public GetFleetDataMartUseCase(FleetMartReader fleetMartReader) {
        this.fleetMartReader = Objects.requireNonNull(fleetMartReader, "fleetMartReader");
    }

    @Override
    public Result execute(Query query) {
        if (query.caller() == null
                || (!query.caller().hasRole(Role.MAINTENANCE) && !query.caller().hasRole(Role.ADMIN))) {
            return new Result.Forbidden();
        }
		
        return new Result.Success(fleetMartReader.findFleet(query.zoneId(), query.vehicleType()));
    }
}
