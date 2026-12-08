package com.urbanmove.reservations.architecture.model.reservation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Tests de la máquina de estados sellada del agregado Reservation (matriz 4 estados × 3 acciones e invariantes). */
final class ReservationStateMachineTest {

    private static final ReservationId RES_ID = new ReservationId("res-0123");
    private static final VehicleId VEH_ID = new VehicleId("veh-0042");
    private static final UserId USER_ID = new UserId("usr-0007");
    private static final ZoneId ZONE_ID = new ZoneId("tafira");
    private static final RideId RIDE_ID = new RideId("ride-0456");
    private static final UUID ORIGIN_CORRELATION = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final Instant RESERVED_AT = Instant.parse("2026-11-15T09:00:00.000Z");
    private static final Instant EXPIRES_AT = Instant.parse("2026-11-15T09:15:00.000Z");
    private static final Instant ACTION_AT = Instant.parse("2026-11-15T09:05:00.000Z");
    private static final CancellationReason USER_REASON = new CancellationReason("Changed plans");

    private static Reservation.Active active() {
        return new Reservation.Active(
                RES_ID, VEH_ID, VehicleType.SCOOTER, USER_ID, ZONE_ID,
                RESERVED_AT, EXPIRES_AT, ORIGIN_CORRELATION, 1L);
    }

    private static Reservation.Cancelled cancelled() {
        return new Reservation.Cancelled(
                RES_ID, VEH_ID, VehicleType.SCOOTER, USER_ID, ZONE_ID,
                RESERVED_AT, EXPIRES_AT, ORIGIN_CORRELATION, 2L,
                ACTION_AT, Optional.of(USER_REASON));
    }

    private static Reservation.Expired expired() {
        return new Reservation.Expired(
                RES_ID, VEH_ID, VehicleType.SCOOTER, USER_ID, ZONE_ID,
                RESERVED_AT, EXPIRES_AT, ORIGIN_CORRELATION, 2L,
                EXPIRES_AT);
    }

    private static Reservation.Converted converted() {
        return new Reservation.Converted(
                RES_ID, VEH_ID, VehicleType.SCOOTER, USER_ID, ZONE_ID,
                RESERVED_AT, EXPIRES_AT, ORIGIN_CORRELATION, 2L,
                ACTION_AT, RIDE_ID);
    }

    static Stream<Arguments> fullTransitionMatrix() {
        return Stream.of(
                // Desde ACTIVE: las 3 transiciones son legales
                Arguments.of("ACTIVE", Reservation.Action.CANCEL, "CANCELLED", active(), true),
                Arguments.of("ACTIVE", Reservation.Action.EXPIRE, "EXPIRED", active(), true),
                Arguments.of("ACTIVE", Reservation.Action.CONVERT, "CONVERTED", active(), true),
                // Desde CANCELLED: todas ilegales
                Arguments.of("CANCELLED", Reservation.Action.CANCEL, "REJECTED", cancelled(), false),
                Arguments.of("CANCELLED", Reservation.Action.EXPIRE, "REJECTED", cancelled(), false),
                Arguments.of("CANCELLED", Reservation.Action.CONVERT, "REJECTED", cancelled(), false),
                // Desde EXPIRED: todas ilegales
                Arguments.of("EXPIRED", Reservation.Action.CANCEL, "REJECTED", expired(), false),
                Arguments.of("EXPIRED", Reservation.Action.EXPIRE, "REJECTED", expired(), false),
                Arguments.of("EXPIRED", Reservation.Action.CONVERT, "REJECTED", expired(), false),
                // Desde CONVERTED: todas ilegales
                Arguments.of("CONVERTED", Reservation.Action.CANCEL, "REJECTED", converted(), false),
                Arguments.of("CONVERTED", Reservation.Action.EXPIRE, "REJECTED", converted(), false),
                Arguments.of("CONVERTED", Reservation.Action.CONVERT, "REJECTED", converted(), false));
    }

    @DisplayName("Matriz completa 4 estados × 3 acciones de Reservation")
    @ParameterizedTest(name = "{0} --{1}--> {2}")
    @MethodSource("fullTransitionMatrix")
    void transitionMatrixMatchesSpecification(
            String fromState,
            Reservation.Action action,
            String expectedOutcome,
            Reservation reservation,
            boolean allowed) {
        switch (action) {
            case CANCEL -> {
                TransitionResult<Reservation.Transitioned<Reservation.Cancelled>, Reservation.Action> result =
                        reservation.cancel(Optional.of(USER_REASON), ACTION_AT);
                if (allowed) {
                    if (result instanceof TransitionResult.Transitioned<
                            Reservation.Transitioned<Reservation.Cancelled>, Reservation.Action>(var payload)) {
                        assertEquals(reservation.version() + 1L, payload.reservation().version());
                        assertEquals(ACTION_AT, payload.reservation().cancelledAt());
                        assertEquals(Optional.of(USER_REASON), payload.reservation().cancellationReason());
                        assertEquals(1, payload.events().size());
                        DomainEvent.ReservationCancelled event = assertInstanceOf(
                                DomainEvent.ReservationCancelled.class, payload.events().get(0));
                        assertEquals(RES_ID, event.reservationId());
                        assertEquals(Optional.of(USER_REASON), event.reason());
                        assertEquals(ACTION_AT, event.occurredAt());
                    } else {
                        throw new AssertionError("Expected Transitioned but got " + result);
                    }
                } else {
                    var rejected = assertInstanceOf(TransitionResult.Rejected.class, result);
                    assertEquals(Reservation.Action.CANCEL, rejected.action());
                }
            }
            case EXPIRE -> {
                TransitionResult<Reservation.Transitioned<Reservation.Expired>, Reservation.Action> result =
                        reservation.expire(EXPIRES_AT);
                if (allowed) {
                    if (result instanceof TransitionResult.Transitioned<
                            Reservation.Transitioned<Reservation.Expired>, Reservation.Action>(var payload)) {
                        assertEquals(reservation.version() + 1L, payload.reservation().version());
                        assertEquals(EXPIRES_AT, payload.reservation().expiredAt());
                        assertEquals(1, payload.events().size());
                        DomainEvent.ReservationExpired event = assertInstanceOf(
                                DomainEvent.ReservationExpired.class, payload.events().get(0));
                        assertEquals(RES_ID, event.reservationId());
                        assertEquals(RESERVED_AT, event.reservedAt());
                        assertEquals(EXPIRES_AT, event.expiredAt());
                        assertEquals(EXPIRES_AT, event.occurredAt());
                    } else {
                        throw new AssertionError("Expected Transitioned but got " + result);
                    }
                } else {
                    var rejected = assertInstanceOf(TransitionResult.Rejected.class, result);
                    assertEquals(Reservation.Action.EXPIRE, rejected.action());
                }
            }
            case CONVERT -> {
                TransitionResult<Reservation.Converted, Reservation.Action> result =
                        reservation.convert(RIDE_ID, ACTION_AT);
                if (allowed) {
                    if (result instanceof TransitionResult.Transitioned<
                            Reservation.Converted, Reservation.Action>(var next)) {
                        assertEquals(reservation.version() + 1L, next.version());
                        assertEquals(ACTION_AT, next.convertedAt());
                        assertEquals(RIDE_ID, next.rideId());
                    } else {
                        throw new AssertionError("Expected Transitioned but got " + result);
                    }
                } else {
                    var rejected = assertInstanceOf(TransitionResult.Rejected.class, result);
                    assertEquals(Reservation.Action.CONVERT, rejected.action());
                }
            }
        }
    }

    @Nested
    @DisplayName("Creación y proyección perezosa de expiración")
    class CreationAndLazyProjection {

        @Test
        void createBuildsActiveReservationVersionOneWithVehicleReservedEvent() {
            Reservation.Created created = Reservation.create(
                    RES_ID, VEH_ID, VehicleType.BIKE, USER_ID, ZONE_ID,
                    RESERVED_AT, Duration.ofMinutes(15), ORIGIN_CORRELATION);

            assertEquals(1L, created.reservation().version());
            assertEquals(EXPIRES_AT, created.reservation().expiresAt());
            assertEquals(ORIGIN_CORRELATION, created.reservation().originCorrelationId());
            assertEquals(1, created.events().size());
            DomainEvent.VehicleReserved event = assertInstanceOf(
                    DomainEvent.VehicleReserved.class, created.events().get(0));
            assertEquals(RES_ID, event.reservationId());
            assertEquals(VEH_ID, event.vehicleId());
            assertEquals(VehicleType.BIKE, event.vehicleType());
            assertEquals(USER_ID, event.userId());
            assertEquals(ZONE_ID, event.zoneId());
            assertEquals(EXPIRES_AT, event.expiresAt());
            assertEquals(RESERVED_AT, event.occurredAt());
        }

        @Test
        void createRejectsZeroOrNegativeTtl() {
            assertThrows(IllegalArgumentException.class, () -> Reservation.create(
                    RES_ID, VEH_ID, VehicleType.BIKE, USER_ID, ZONE_ID,
                    RESERVED_AT, Duration.ZERO, ORIGIN_CORRELATION));
            assertThrows(IllegalArgumentException.class, () -> Reservation.create(
                    RES_ID, VEH_ID, VehicleType.BIKE, USER_ID, ZONE_ID,
                    RESERVED_AT, Duration.ofSeconds(-1), ORIGIN_CORRELATION));
        }

        @Test
        void activeIsNotExpiredOneMillisecondBeforeExpiresAt() {
            Reservation.Active current = active();
            Instant before = EXPIRES_AT.minusMillis(1);
            assertFalse(current.isExpiredAt(before));
            assertSame(current, current.projectIfExpired(before));
        }

        @Test
        void activeProjectsAsExpiredExactlyAtExpiresAtKeepingSameVersion() {
            Reservation.Active current = active();
            assertTrue(current.isExpiredAt(EXPIRES_AT));

            Reservation projected = current.projectIfExpired(EXPIRES_AT);
            Reservation.Expired exp = assertInstanceOf(Reservation.Expired.class, projected);
            assertEquals(EXPIRES_AT, exp.expiredAt());
            assertEquals(current.version(), exp.version());
            assertEquals(current.originCorrelationId(), exp.originCorrelationId());
        }

        @Test
        void activeProjectsAsExpiredAfterExpiresAtWithDeterministicExpiredAt() {
            Reservation.Active current = active();
            Instant later = EXPIRES_AT.plusSeconds(300);

            Reservation.Expired exp = assertInstanceOf(Reservation.Expired.class, current.projectIfExpired(later));
            assertEquals(EXPIRES_AT, exp.expiredAt());
            assertEquals(current.version(), exp.version());
        }

        @Test
        void terminalStatesReturnThemselvesOnProjectIfExpired() {
            Reservation.Cancelled c = cancelled();
            Reservation.Expired e = expired();
            Reservation.Converted v = converted();
            Instant later = EXPIRES_AT.plusSeconds(60);

            assertSame(c, c.projectIfExpired(later));
            assertSame(e, e.projectIfExpired(later));
            assertSame(v, v.projectIfExpired(later));
        }
    }

    @Nested
    @DisplayName("Invariantes de dominio de los estados")
    class Invariants {

        @Test
        void rejectsVersionLessThanOne() {
            assertThrows(IllegalArgumentException.class, () -> new Reservation.Active(
                    RES_ID, VEH_ID, VehicleType.BIKE, USER_ID, ZONE_ID,
                    RESERVED_AT, EXPIRES_AT, ORIGIN_CORRELATION, 0L));
            assertThrows(IllegalArgumentException.class, () -> new Reservation.Cancelled(
                    RES_ID, VEH_ID, VehicleType.BIKE, USER_ID, ZONE_ID,
                    RESERVED_AT, EXPIRES_AT, ORIGIN_CORRELATION, 0L, ACTION_AT, Optional.empty()));
            assertThrows(IllegalArgumentException.class, () -> new Reservation.Expired(
                    RES_ID, VEH_ID, VehicleType.BIKE, USER_ID, ZONE_ID,
                    RESERVED_AT, EXPIRES_AT, ORIGIN_CORRELATION, 0L, EXPIRES_AT));
            assertThrows(IllegalArgumentException.class, () -> new Reservation.Converted(
                    RES_ID, VEH_ID, VehicleType.BIKE, USER_ID, ZONE_ID,
                    RESERVED_AT, EXPIRES_AT, ORIGIN_CORRELATION, 0L, ACTION_AT, RIDE_ID));
        }

        @Test
        void rejectsTimestampsBeforeReservedAt() {
            Instant before = RESERVED_AT.minusSeconds(1);
            assertThrows(IllegalArgumentException.class, () -> new Reservation.Active(
                    RES_ID, VEH_ID, VehicleType.BIKE, USER_ID, ZONE_ID,
                    RESERVED_AT, before, ORIGIN_CORRELATION, 1L));
            assertThrows(IllegalArgumentException.class, () -> new Reservation.Cancelled(
                    RES_ID, VEH_ID, VehicleType.BIKE, USER_ID, ZONE_ID,
                    RESERVED_AT, EXPIRES_AT, ORIGIN_CORRELATION, 2L, before, Optional.empty()));
            assertThrows(IllegalArgumentException.class, () -> new Reservation.Expired(
                    RES_ID, VEH_ID, VehicleType.BIKE, USER_ID, ZONE_ID,
                    RESERVED_AT, EXPIRES_AT, ORIGIN_CORRELATION, 2L, before));
            assertThrows(IllegalArgumentException.class, () -> new Reservation.Converted(
                    RES_ID, VEH_ID, VehicleType.BIKE, USER_ID, ZONE_ID,
                    RESERVED_AT, EXPIRES_AT, ORIGIN_CORRELATION, 2L, before, RIDE_ID));
        }

        @Test
        void enforcesTemporalGuardsOnExpireCancelCompensateAndPreservesConvertM1c() {
            Reservation.Active active = active();

            // expire(asOf) rechaza antes de expiresAt y acepta en/después de expiresAt
            var earlyExpire = assertInstanceOf(
                    TransitionResult.Rejected.class, active.expire(EXPIRES_AT.minusMillis(1)));
            assertEquals(Reservation.Action.EXPIRE, earlyExpire.action());
            assertInstanceOf(TransitionResult.Transitioned.class, active.expire(EXPIRES_AT));

            // cancel de usuario rechaza en/después de expiresAt
            var expiredCancelAtBoundary = assertInstanceOf(
                    TransitionResult.Rejected.class, active.cancel(Optional.of(USER_REASON), EXPIRES_AT));
            assertEquals(Reservation.Action.CANCEL, expiredCancelAtBoundary.action());
            var expiredCancelAfter = assertInstanceOf(
                    TransitionResult.Rejected.class, active.cancel(Optional.of(USER_REASON), EXPIRES_AT.plusSeconds(1)));
            assertEquals(Reservation.Action.CANCEL, expiredCancelAfter.action());

            // compensate cancela aunque now >= expiresAt si existe solape (expiresAt > overlapAt)
            CancellationReason sysReason = CancellationReason.systemCompensationVehicleTaken(RIDE_ID);
            var compensated = assertInstanceOf(
                    TransitionResult.Transitioned.class,
                    active.compensate(sysReason, EXPIRES_AT.plusSeconds(30), EXPIRES_AT.minusSeconds(1)));
            Reservation.Transitioned<?> payload = (Reservation.Transitioned<?>) compensated.value();
            assertInstanceOf(Reservation.Cancelled.class, payload.reservation());

            // compensate rechaza si no hay solape (expiresAt <= overlapAt) o si el motivo no es SYSTEM_COMPENSATION
            assertInstanceOf(
                    TransitionResult.Rejected.class,
                    active.compensate(sysReason, EXPIRES_AT.plusSeconds(30), EXPIRES_AT));
            assertInstanceOf(
                    TransitionResult.Rejected.class,
                    active.compensate(USER_REASON, ACTION_AT, ACTION_AT));
            assertInstanceOf(
                    TransitionResult.Rejected.class,
                    cancelled().compensate(sysReason, ACTION_AT, ACTION_AT));
            assertInstanceOf(
                    TransitionResult.Rejected.class,
                    expired().compensate(sysReason, ACTION_AT, ACTION_AT));
            assertInstanceOf(
                    TransitionResult.Rejected.class,
                    converted().compensate(sysReason, ACTION_AT, ACTION_AT));

            // convert (R3a / M1c) sigue convirtiendo aunque now >= expiresAt
            assertInstanceOf(
                    TransitionResult.Transitioned.class,
                    active.convert(RIDE_ID, EXPIRES_AT.plusSeconds(20)));
        }
    }
}
