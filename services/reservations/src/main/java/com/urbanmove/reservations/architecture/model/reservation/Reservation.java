package com.urbanmove.reservations.architecture.model.reservation;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Agregado de reserva modelado como jerarquía sellada de estados (`ACTIVE -> CANCELLED | EXPIRED | CONVERTED`). */
public sealed interface Reservation
        permits Reservation.Active, Reservation.Cancelled, Reservation.Expired, Reservation.Converted {

    ReservationId reservationId();

    VehicleId vehicleId();

    VehicleType vehicleType();

    UserId userId();

    ZoneId zoneId();

    Instant reservedAt();

    Instant expiresAt();

    UUID originCorrelationId();

    long version();

    TransitionResult<Transitioned<Cancelled>, Action> cancel(Optional<CancellationReason> reason, Instant now);

    TransitionResult<Transitioned<Cancelled>, Action> compensate(
            CancellationReason reason, Instant now, Instant overlapAt);

    TransitionResult<Transitioned<Expired>, Action> expire(Instant asOf);

    TransitionResult<Converted, Action> convert(RideId rideId, Instant now);

    default Reservation projectIfExpired(Instant now) {
        return this;
    }

    static Created create(
            ReservationId reservationId,
            VehicleId vehicleId,
            VehicleType vehicleType,
            UserId userId,
            ZoneId zoneId,
            Instant reservedAt,
            Duration ttl,
            UUID originCorrelationId) {
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        Instant expiresAt = reservedAt.plus(ttl);
        Active active = new Active(
                reservationId,
                vehicleId,
                vehicleType,
                userId,
                zoneId,
                reservedAt,
                expiresAt,
                originCorrelationId,
                1L);
        DomainEvent reservedEvent = new DomainEvent.VehicleReserved(
                reservationId, vehicleId, vehicleType, userId, zoneId, expiresAt, reservedAt);
        return new Created(active, List.of(reservedEvent));
    }

    /** Acción de transición sobre la máquina de estados de la reserva. */
    enum Action {
        CANCEL,
        EXPIRE,
        CONVERT
    }

    /** Resultado de crear una reserva junto con los eventos de dominio generados. */
    record Created(Active reservation, List<DomainEvent> events) {

        public Created {
            events = List.copyOf(events);
        }
    }

    /** Resultado de una transición que produce un nuevo estado y eventos de dominio. */
    record Transitioned<R extends Reservation>(R reservation, List<DomainEvent> events) {

        public Transitioned {
            events = List.copyOf(events);
        }
    }

    /** Reserva vigente durante su ventana de validez. */
    record Active(
            ReservationId reservationId,
            VehicleId vehicleId,
            VehicleType vehicleType,
            UserId userId,
            ZoneId zoneId,
            Instant reservedAt,
            Instant expiresAt,
            UUID originCorrelationId,
            long version) implements Reservation {

        public Active {
            if (version < 1L) {
                throw new IllegalArgumentException("version must be >= 1");
            }
            if (expiresAt.isBefore(reservedAt)) {
                throw new IllegalArgumentException("expiresAt must not be before reservedAt");
            }
        }

        public boolean isExpiredAt(Instant now) {
            return !now.isBefore(expiresAt);
        }

        @Override
        public Reservation projectIfExpired(Instant now) {
            if (isExpiredAt(now)) {
                return new Expired(
                        reservationId,
                        vehicleId,
                        vehicleType,
                        userId,
                        zoneId,
                        reservedAt,
                        expiresAt,
                        originCorrelationId,
                        version,
                        expiresAt);
            }
            return this;
        }

        @Override
        public TransitionResult<Transitioned<Cancelled>, Action> cancel(
                Optional<CancellationReason> reason, Instant now) {
            if (isExpiredAt(now)) {
                return new TransitionResult.Rejected<>(
                        Action.CANCEL, "Cannot cancel an expired reservation.");
            }
            Cancelled cancelled = new Cancelled(
                    reservationId,
                    vehicleId,
                    vehicleType,
                    userId,
                    zoneId,
                    reservedAt,
                    expiresAt,
                    originCorrelationId,
                    version + 1L,
                    now,
                    reason);
            DomainEvent event = new DomainEvent.ReservationCancelled(
                    reservationId, vehicleId, vehicleType, userId, zoneId, reason, now);
            return new TransitionResult.Transitioned<>(new Transitioned<>(cancelled, List.of(event)));
        }

        @Override
        public TransitionResult<Transitioned<Cancelled>, Action> compensate(
                CancellationReason reason, Instant now, Instant overlapAt) {
            if (!reason.isSystemCompensation()) {
                return new TransitionResult.Rejected<>(
                        Action.CANCEL, "Compensation requires a SYSTEM_COMPENSATION reason.");
            }
            if (!expiresAt.isAfter(overlapAt)) {
                return new TransitionResult.Rejected<>(
                        Action.CANCEL, "Cannot compensate a reservation already expired at overlap instant.");
            }
            Cancelled cancelled = new Cancelled(
                    reservationId,
                    vehicleId,
                    vehicleType,
                    userId,
                    zoneId,
                    reservedAt,
                    expiresAt,
                    originCorrelationId,
                    version + 1L,
                    now,
                    Optional.of(reason));
            DomainEvent event = new DomainEvent.ReservationCancelled(
                    reservationId, vehicleId, vehicleType, userId, zoneId, Optional.of(reason), now);
            return new TransitionResult.Transitioned<>(new Transitioned<>(cancelled, List.of(event)));
        }

        @Override
        public TransitionResult<Transitioned<Expired>, Action> expire(Instant asOf) {
            if (!isExpiredAt(asOf)) {
                return new TransitionResult.Rejected<>(
                        Action.EXPIRE, "Cannot expire an ACTIVE reservation before expiresAt.");
            }
            Expired expired = new Expired(
                    reservationId,
                    vehicleId,
                    vehicleType,
                    userId,
                    zoneId,
                    reservedAt,
                    expiresAt,
                    originCorrelationId,
                    version + 1L,
                    expiresAt);
            DomainEvent event = new DomainEvent.ReservationExpired(
                    reservationId, vehicleId, vehicleType, userId, zoneId, reservedAt, expiresAt, expiresAt);
            return new TransitionResult.Transitioned<>(new Transitioned<>(expired, List.of(event)));
        }

        @Override
        public TransitionResult<Converted, Action> convert(RideId rideId, Instant now) {
            Converted converted = new Converted(
                    reservationId,
                    vehicleId,
                    vehicleType,
                    userId,
                    zoneId,
                    reservedAt,
                    expiresAt,
                    originCorrelationId,
                    version + 1L,
                    now,
                    rideId);
            return new TransitionResult.Transitioned<>(converted);
        }
    }

    /** Reserva cancelada por el usuario o por compensación automática del sistema. */
    record Cancelled(
            ReservationId reservationId,
            VehicleId vehicleId,
            VehicleType vehicleType,
            UserId userId,
            ZoneId zoneId,
            Instant reservedAt,
            Instant expiresAt,
            UUID originCorrelationId,
            long version,
            Instant cancelledAt,
            Optional<CancellationReason> cancellationReason) implements Reservation {

        public Cancelled {
            if (version < 1L) {
                throw new IllegalArgumentException("version must be >= 1");
            }
            if (expiresAt.isBefore(reservedAt)) {
                throw new IllegalArgumentException("expiresAt must not be before reservedAt");
            }
            if (cancelledAt.isBefore(reservedAt)) {
                throw new IllegalArgumentException("cancelledAt must not be before reservedAt");
            }
        }

        @Override
        public TransitionResult<Transitioned<Cancelled>, Action> cancel(
                Optional<CancellationReason> reason, Instant now) {
            return new TransitionResult.Rejected<>(Action.CANCEL, "Reservation is already CANCELLED.");
        }

        @Override
        public TransitionResult<Transitioned<Cancelled>, Action> compensate(
                CancellationReason reason, Instant now, Instant overlapAt) {
            return new TransitionResult.Rejected<>(Action.CANCEL, "Reservation is already CANCELLED.");
        }

        @Override
        public TransitionResult<Transitioned<Expired>, Action> expire(Instant asOf) {
            return new TransitionResult.Rejected<>(Action.EXPIRE, "Cannot expire a CANCELLED reservation.");
        }

        @Override
        public TransitionResult<Converted, Action> convert(RideId rideId, Instant now) {
            return new TransitionResult.Rejected<>(Action.CONVERT, "Cannot convert a CANCELLED reservation.");
        }
    }

    /** Reserva caducada al superar su ventana de vigencia (`expiredAt = expiresAt`). */
    record Expired(
            ReservationId reservationId,
            VehicleId vehicleId,
            VehicleType vehicleType,
            UserId userId,
            ZoneId zoneId,
            Instant reservedAt,
            Instant expiresAt,
            UUID originCorrelationId,
            long version,
            Instant expiredAt) implements Reservation {

        public Expired {
            if (version < 1L) {
                throw new IllegalArgumentException("version must be >= 1");
            }
            if (expiresAt.isBefore(reservedAt)) {
                throw new IllegalArgumentException("expiresAt must not be before reservedAt");
            }
            if (expiredAt.isBefore(reservedAt)) {
                throw new IllegalArgumentException("expiredAt must not be before reservedAt");
            }
        }

        @Override
        public TransitionResult<Transitioned<Cancelled>, Action> cancel(
                Optional<CancellationReason> reason, Instant now) {
            return new TransitionResult.Rejected<>(Action.CANCEL, "Cannot cancel an EXPIRED reservation.");
        }

        @Override
        public TransitionResult<Transitioned<Cancelled>, Action> compensate(
                CancellationReason reason, Instant now, Instant overlapAt) {
            return new TransitionResult.Rejected<>(Action.CANCEL, "Cannot compensate an EXPIRED reservation.");
        }

        @Override
        public TransitionResult<Transitioned<Expired>, Action> expire(Instant asOf) {
            return new TransitionResult.Rejected<>(Action.EXPIRE, "Reservation is already EXPIRED.");
        }

        @Override
        public TransitionResult<Converted, Action> convert(RideId rideId, Instant now) {
            return new TransitionResult.Rejected<>(Action.CONVERT, "Cannot convert an EXPIRED reservation.");
        }
    }

    /** Reserva convertida en un viaje activo al consumir `RideStarted`. */
    record Converted(
            ReservationId reservationId,
            VehicleId vehicleId,
            VehicleType vehicleType,
            UserId userId,
            ZoneId zoneId,
            Instant reservedAt,
            Instant expiresAt,
            UUID originCorrelationId,
            long version,
            Instant convertedAt,
            RideId rideId) implements Reservation {

        public Converted {
            if (version < 1L) {
                throw new IllegalArgumentException("version must be >= 1");
            }
            if (expiresAt.isBefore(reservedAt)) {
                throw new IllegalArgumentException("expiresAt must not be before reservedAt");
            }
            if (convertedAt.isBefore(reservedAt)) {
                throw new IllegalArgumentException("convertedAt must not be before reservedAt");
            }
        }

        @Override
        public TransitionResult<Transitioned<Cancelled>, Action> cancel(
                Optional<CancellationReason> reason, Instant now) {
            return new TransitionResult.Rejected<>(Action.CANCEL, "Cannot cancel a CONVERTED reservation.");
        }

        @Override
        public TransitionResult<Transitioned<Cancelled>, Action> compensate(
                CancellationReason reason, Instant now, Instant overlapAt) {
            return new TransitionResult.Rejected<>(Action.CANCEL, "Cannot compensate a CONVERTED reservation.");
        }

        @Override
        public TransitionResult<Transitioned<Expired>, Action> expire(Instant asOf) {
            return new TransitionResult.Rejected<>(Action.EXPIRE, "Cannot expire a CONVERTED reservation.");
        }

        @Override
        public TransitionResult<Converted, Action> convert(RideId rideId, Instant now) {
            return new TransitionResult.Rejected<>(Action.CONVERT, "Reservation is already CONVERTED.");
        }
    }
}
