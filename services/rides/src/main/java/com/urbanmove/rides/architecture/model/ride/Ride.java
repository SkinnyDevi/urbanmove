package com.urbanmove.rides.architecture.model.ride;

import com.urbanmove.rides.architecture.model.TransitionResult;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Agregado de viaje modelado como jerarquía sellada de estados (`ACTIVE -> FINISHED`). */
public sealed interface Ride permits Ride.Active, Ride.Finished {

    RideId rideId();

    VehicleId vehicleId();

    VehicleType vehicleType();

    UserId userId();

    Optional<ReservationId> reservationId();

    ZoneId originZoneId();

    Instant startedAt();

    long version();

    TransitionResult<Transitioned<Finished>, Action> finish(
            ZoneId destinationZoneId,
            Optional<DistanceKm> distanceKm,
            Instant finishedAt,
            RidePricingStrategy pricingStrategy);

    static Started start(
            RideId rideId,
            VehicleId vehicleId,
            VehicleType vehicleType,
            UserId userId,
            Optional<ReservationId> reservationId,
            ZoneId originZoneId,
            Instant startedAt) {
        Active active = new Active(
                rideId, vehicleId, vehicleType, userId, reservationId, originZoneId, startedAt, 1L);
        DomainEvent event = new DomainEvent.RideStarted(
                rideId, vehicleId, vehicleType, userId, reservationId, originZoneId, startedAt, startedAt);
        return new Started(active, List.of(event));
    }

    /** Acción de transición sobre la máquina de estados del viaje. */
    enum Action {
        FINISH
    }

    /** Resultado de iniciar un viaje junto con el evento `RideStarted`. */
    record Started(Active ride, List<DomainEvent> events) {

        public Started {
            events = List.copyOf(events);
        }
    }

    /** Resultado de una transición de estado con los eventos de dominio generados. */
    record Transitioned<R extends Ride>(R ride, List<DomainEvent> events) {

        public Transitioned {
            events = List.copyOf(events);
        }
    }

    /** Viaje en curso (`status = ACTIVE`). */
    record Active(
            RideId rideId,
            VehicleId vehicleId,
            VehicleType vehicleType,
            UserId userId,
            Optional<ReservationId> reservationId,
            ZoneId originZoneId,
            Instant startedAt,
            long version) implements Ride {

        public Active {
            if (version < 1L) {
                throw new IllegalArgumentException("version must be >= 1");
            }
        }

        @Override
        public TransitionResult<Transitioned<Finished>, Action> finish(
                ZoneId destinationZoneId,
                Optional<DistanceKm> distanceKm,
                Instant finishedAt,
                RidePricingStrategy pricingStrategy) {
            Instant effectiveFinishedAt = finishedAt.isBefore(startedAt) ? startedAt : finishedAt;
            long durationSeconds = Duration.between(startedAt, effectiveFinishedAt).getSeconds();
            Money cost = pricingStrategy.calculate(durationSeconds);
            Finished finished = new Finished(
                    rideId,
                    vehicleId,
                    vehicleType,
                    userId,
                    reservationId,
                    originZoneId,
                    destinationZoneId,
                    startedAt,
                    effectiveFinishedAt,
                    durationSeconds,
                    distanceKm,
                    cost,
                    version + 1L);
            DomainEvent event = new DomainEvent.RideFinished(
                    rideId,
                    vehicleId,
                    vehicleType,
                    userId,
                    originZoneId,
                    destinationZoneId,
                    startedAt,
                    effectiveFinishedAt,
                    durationSeconds,
                    distanceKm,
                    cost,
                    effectiveFinishedAt);
            return new TransitionResult.Transitioned<>(new Transitioned<>(finished, List.of(event)));
        }
    }

    /** Viaje finalizado (`status = FINISHED`, estado terminal). */
    record Finished(
            RideId rideId,
            VehicleId vehicleId,
            VehicleType vehicleType,
            UserId userId,
            Optional<ReservationId> reservationId,
            ZoneId originZoneId,
            ZoneId destinationZoneId,
            Instant startedAt,
            Instant finishedAt,
            long durationSeconds,
            Optional<DistanceKm> distanceKm,
            Money preliminaryCost,
            long version) implements Ride {

        public Finished {
            if (version < 1L) {
                throw new IllegalArgumentException("version must be >= 1");
            }
            if (finishedAt.isBefore(startedAt)) {
                throw new IllegalArgumentException("finishedAt must not be before startedAt");
            }
            if (durationSeconds < 0L) {
                throw new IllegalArgumentException("durationSeconds must be >= 0");
            }
        }

        @Override
        public TransitionResult<Transitioned<Finished>, Action> finish(
                ZoneId destinationZoneId,
                Optional<DistanceKm> distanceKm,
                Instant finishedAt,
                RidePricingStrategy pricingStrategy) {
            return new TransitionResult.Rejected<>(Action.FINISH, "Ride is already FINISHED");
        }
    }
}
