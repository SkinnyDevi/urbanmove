package com.urbanmove.analytics.architecture.usecases.demand;

import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.common.InstantRange;
import com.urbanmove.analytics.architecture.model.demand.DemandGrain;
import com.urbanmove.analytics.architecture.ports.in.demand.GetDemandDataMart;
import com.urbanmove.analytics.architecture.ports.out.persistence.DemandMartReader;
import java.util.Objects;

/** Caso de uso: consultar el Data Mart `dm_demand`. */
public final class GetDemandDataMartUseCase implements GetDemandDataMart {

    private final DemandMartReader demandMartReader;

    public GetDemandDataMartUseCase(DemandMartReader demandMartReader) {
        this.demandMartReader = Objects.requireNonNull(demandMartReader, "demandMartReader");
    }

    @Override
    public Result execute(Query query) {
        if (query.caller() == null
                || (!query.caller().hasRole(Role.MAINTENANCE) && !query.caller().hasRole(Role.ADMIN))) {
            return new Result.Forbidden();
        }
        DemandGrain grain = query.grain() != null ? query.grain() : DemandGrain.ZONE_HOUR_TYPE;
        InstantRange range = query.range() != null ? query.range() : InstantRange.UNBOUNDED;
        return new Result.Success(demandMartReader.findDemand(
                grain,
                query.zoneId(),
                query.vehicleType(),
                range,
                query.onlyHotspots()));
    }
}
