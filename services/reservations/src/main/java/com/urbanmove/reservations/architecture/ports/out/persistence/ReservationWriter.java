package com.urbanmove.reservations.architecture.ports.out.persistence;

import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Puerto de salida transaccional para persistir reservas, candados, outbox y efectos de eventos de viaje. */
public interface ReservationWriter {

    CreateOutcome create(
            Reservation.Active reservation,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now);

    CancelOutcome cancel(
            Reservation.Cancelled cancelled,
            long expectedVersion,
            Instant now,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events);

    ExpireOutcome expire(
            Reservation.Expired expired,
            long expectedVersion,
            List<EventDispatcher.OutgoingEvent> events);

    /** Variante de `TX-EXP` para el barrido: sin reintentos de conflicto y con timeout acotado. */
    default ExpireOutcome expireForSweep(
            Reservation.Expired expired,
            long expectedVersion,
            List<EventDispatcher.OutgoingEvent> events) {
        return expire(expired, expectedVersion, events);
    }

    /** Mueve a cuarentena (`gsi1pk = BROKEN_HOLDS`) una reserva `ACTIVE` con invariante de HOLD rota. */
    void quarantineBrokenHold(Reservation.Active reservation);

    RideStartedWriteOutcome applyRideStarted(RideStartedPlan plan);

    RideFinishedWriteOutcome applyRideFinished(
            UUID eventId,
            RideId rideId,
            VehicleId vehicleId,
            Instant finishedAt,
            Instant processedAt);

    /** Resultado de `TX-CREATE`. */
    sealed interface CreateOutcome
            permits CreateOutcome.Created,
                    CreateOutcome.IdempotencyKeyConflict,
                    CreateOutcome.VehicleInUseConflict,
                    CreateOutcome.VehicleHoldConflict,
                    CreateOutcome.UserHoldConflict,
                    CreateOutcome.ConcurrentConflict {

        record Created() implements CreateOutcome {
        }

        record IdempotencyKeyConflict() implements CreateOutcome {
        }

        record VehicleInUseConflict() implements CreateOutcome {
        }

        record VehicleHoldConflict() implements CreateOutcome {
        }

        record UserHoldConflict() implements CreateOutcome {
        }

        record ConcurrentConflict() implements CreateOutcome {
        }
    }

    /** Resultado de `TX-CANCEL`. */
    sealed interface CancelOutcome
            permits CancelOutcome.Cancelled,
                    CancelOutcome.IdempotencyKeyConflict,
                    CancelOutcome.StateOrVersionConflict,
                    CancelOutcome.ConcurrentConflict {

        record Cancelled() implements CancelOutcome {
        }

        record IdempotencyKeyConflict() implements CancelOutcome {
        }

        record StateOrVersionConflict() implements CancelOutcome {
        }

        record ConcurrentConflict() implements CancelOutcome {
        }
    }

    /** Resultado de `TX-EXP`. */
    sealed interface ExpireOutcome
            permits ExpireOutcome.Expired,
                    ExpireOutcome.AlreadyClosedOrModified,
                    ExpireOutcome.BrokenHoldInvariant,
                    ExpireOutcome.ConcurrentConflict {

        record Expired() implements ExpireOutcome {
        }

        record AlreadyClosedOrModified() implements ExpireOutcome {
        }

        record BrokenHoldInvariant() implements ExpireOutcome {
        }

        record ConcurrentConflict() implements ExpireOutcome {
        }
    }

    /** Plan transaccional completo a ejecutar atómicamente en `TX-RIDE-STARTED`. */
    record RideStartedPlan(
            UUID eventId,
            Instant processedAt,
            Optional<ActiveRideWrite> activeRideWrite,
            Optional<VehicleId> guardVehicleHoldAbsent,
            List<RideStartedEffect> effects) {

        public RideStartedPlan {
            effects = List.copyOf(effects);
        }
    }

    /** Escritura condicional del marcador `VEHICLE#<vehicleId>#RIDE` con guarda contra `RIDE_ENDED#<rideId>`. */
    record ActiveRideWrite(
            VehicleId vehicleId,
            RideId rideId,
            UserId userId,
            Instant startedAt,
            Instant markerExpiresAt) {
    }

    /** Efecto tipado sobre una reserva producido por las reglas componibles de `RideStarted`. */
    sealed interface RideStartedEffect
            permits RideStartedEffect.ConvertReservation,
                    RideStartedEffect.CompensateReservation,
                    RideStartedEffect.ExpireReservation {

        record ConvertReservation(Reservation.Converted converted, long expectedVersion)
                implements RideStartedEffect {
        }

        record CompensateReservation(
                Reservation.Cancelled cancelled,
                long expectedVersion,
                EventDispatcher.OutgoingEvent event) implements RideStartedEffect {
        }

        record ExpireReservation(
                Reservation.Expired expired,
                long expectedVersion,
                EventDispatcher.OutgoingEvent event) implements RideStartedEffect {
        }
    }

    /** Resultado tipado de `TX-RIDE-STARTED`. */
    sealed interface RideStartedWriteOutcome
            permits RideStartedWriteOutcome.Applied,
                    RideStartedWriteOutcome.Duplicate,
                    RideStartedWriteOutcome.ActiveRideMarkerConflict,
                    RideStartedWriteOutcome.HoldStateConflict {

        record Applied() implements RideStartedWriteOutcome {
        }

        record Duplicate() implements RideStartedWriteOutcome {
        }

        record ActiveRideMarkerConflict() implements RideStartedWriteOutcome {
        }

        record HoldStateConflict() implements RideStartedWriteOutcome {
        }
    }

    /** Resultado tipado de `TX-RIDE-FINISHED`. */
    sealed interface RideFinishedWriteOutcome
            permits RideFinishedWriteOutcome.MarkerReleasedOrAbsent,
                    RideFinishedWriteOutcome.MarkerOwnedByOtherRide,
                    RideFinishedWriteOutcome.Duplicate {

        /** Transacción completa aplicada: el marcador de este viaje se borró o no existía. */
        record MarkerReleasedOrAbsent() implements RideFinishedWriteOutcome {
        }

        /** Lápida escrita sin borrar el marcador porque pertenece a otro viaje. */
        record MarkerOwnedByOtherRide() implements RideFinishedWriteOutcome {
        }

        record Duplicate() implements RideFinishedWriteOutcome {
        }
    }
}
