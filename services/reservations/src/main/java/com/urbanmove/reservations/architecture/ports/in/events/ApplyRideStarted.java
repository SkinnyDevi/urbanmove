package com.urbanmove.reservations.architecture.ports.in.events;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Puerto de entrada: aplicar de forma idempotente el evento `RideStarted` recibido del bus. */
public interface ApplyRideStarted {

    Result execute(Command command);

    /** Hecho validado `RideStarted` traducido desde el bus de eventos. */
    record Command(
            UUID eventId,
            RideId rideId,
            VehicleId vehicleId,
            VehicleType vehicleType,
            UserId userId,
            Optional<ReservationId> reservationId,
            ZoneId originZoneId,
            Instant startedAt,
            UUID correlationId) {
    }

    /** Resumen de efectos aplicados y avisos de auditoría al procesar `RideStarted`. */
    record AppliedSummary(
            boolean activeRideMarkerWritten,
            Optional<ReservationId> convertedReservationId,
            List<ReservationId> compensatedReservationIds,
            List<ReservationId> expiredReservationIds,
            List<String> auditWarnings) {

        public AppliedSummary {
            compensatedReservationIds = List.copyOf(compensatedReservationIds);
            expiredReservationIds = List.copyOf(expiredReservationIds);
            auditWarnings = List.copyOf(auditWarnings);
        }
    }

    /** Resultado sellado del procesamiento de `RideStarted`. */
    sealed interface Result permits Result.Applied, Result.Duplicate, Result.StaleIgnored {

        record Applied(AppliedSummary summary) implements Result {
        }

        record Duplicate() implements Result {
        }

        record StaleIgnored(String reason) implements Result {
        }
    }
}
