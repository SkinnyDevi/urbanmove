package com.urbanmove.analytics.architecture.usecases.rides;

import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.ports.in.rides.GetRidesDataMart;
import com.urbanmove.analytics.architecture.ports.out.persistence.RidesMartReader;
import java.util.Objects;

/** Caso de uso: consultar el Data Mart `dm_rides`. */
public final class GetRidesDataMartUseCase implements GetRidesDataMart {

    private final RidesMartReader ridesMartReader;

    public GetRidesDataMartUseCase(RidesMartReader ridesMartReader) {
        this.ridesMartReader = Objects.requireNonNull(ridesMartReader, "ridesMartReader");
    }

    @Override
    public Result execute(Query query) {
        if (query.caller() == null
                || (!query.caller().hasRole(Role.MAINTENANCE) && !query.caller().hasRole(Role.ADMIN))) {
            return new Result.Forbidden();
        }
        PeriodType periodType = query.periodType() != null ? query.periodType() : PeriodType.DAY;
        return new Result.Success(ridesMartReader.findRides(
                periodType,
                query.period(),
                query.originZoneId(),
                query.destinationZoneId(),
                query.vehicleType(),
                query.timeSlot()));
    }
}
