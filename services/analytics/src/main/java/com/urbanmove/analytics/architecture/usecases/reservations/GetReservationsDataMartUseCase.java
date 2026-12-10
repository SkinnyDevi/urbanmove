package com.urbanmove.analytics.architecture.usecases.reservations;

import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.ports.in.reservations.GetReservationsDataMart;
import com.urbanmove.analytics.architecture.ports.out.persistence.ReservationsMartReader;
import java.util.Objects;

/** Caso de uso: consultar el Data Mart `dm_reservations`. */
public final class GetReservationsDataMartUseCase implements GetReservationsDataMart {

    private final ReservationsMartReader reservationsMartReader;

    public GetReservationsDataMartUseCase(ReservationsMartReader reservationsMartReader) {
        this.reservationsMartReader = Objects.requireNonNull(reservationsMartReader, "reservationsMartReader");
    }

    @Override
    public Result execute(Query query) {
        if (query.caller() == null
                || (!query.caller().hasRole(Role.MAINTENANCE) && !query.caller().hasRole(Role.ADMIN))) {
            return new Result.Forbidden();
        }
        PeriodType periodType = query.periodType() != null ? query.periodType() : PeriodType.DAY;
        return new Result.Success(reservationsMartReader.findReservations(
                periodType,
                query.period(),
                query.zoneId(),
                query.vehicleType()));
    }
}
