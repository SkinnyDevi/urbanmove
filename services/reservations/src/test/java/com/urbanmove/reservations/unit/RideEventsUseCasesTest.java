package com.urbanmove.reservations.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ConvertedReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.DomainEvent;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationDetails;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationWindow;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideFinished;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.usecases.events.ApplyRideFinishedUseCase;
import com.urbanmove.reservations.architecture.usecases.events.started.ApplyRideStartedUseCase;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.ActiveRideMarkerRule;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.ClosedReservationAuditRule;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.OtherUserVehicleHoldCompensationRule;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.OtherVehicleUserHoldCompensationRule;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.OwnVehicleHoldConversionRule;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Tests unitarios exhaustivos de `ApplyRideStartedUseCase` (R1–R5, C1, N1, N2/P3, N5, A1, M1) y `ApplyRideFinishedUseCase`. */
final class RideEventsUseCasesTest {

    private static final Instant T0 = Instant.parse("2026-11-15T10:00:00.000Z");
    private static final UserId USER_A = new UserId("usr-a");
    private static final UserId USER_B = new UserId("usr-b");
    private static final VehicleId V1 = new VehicleId("veh-1");
    private static final VehicleId V2 = new VehicleId("veh-2");
    private static final ZoneId ZONE = new ZoneId("tafira");
    private static final RideId RIDE_1 = new RideId("ride-1");
    private static final RideId RIDE_2 = new RideId("ride-2");

    private MutableClock clock;
    private InMemoryReservationsStore store;
    private RecordingEventDispatcher dispatcher;
    private ApplyRideStartedUseCase rideStartedUseCase;
    private ApplyRideFinishedUseCase rideFinishedUseCase;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(T0);
        store = new InMemoryReservationsStore();
        dispatcher = new RecordingEventDispatcher();
        rideStartedUseCase = new ApplyRideStartedUseCase(
                store,
                store,
                store,
                dispatcher,
                List.of(
                        new ActiveRideMarkerRule(),
                        new OwnVehicleHoldConversionRule(),
                        new OtherUserVehicleHoldCompensationRule(UUID::randomUUID),
                        new OtherVehicleUserHoldCompensationRule(UUID::randomUUID),
                        new ClosedReservationAuditRule()),
                clock);
        rideFinishedUseCase = new ApplyRideFinishedUseCase(store, store, clock);
    }

    @Test
    void convertsOwnHoldAndWritesActiveRideMarkerWith24hTtlFromStartedAt() {
        ReservationId resId = new ReservationId("res-own");
        store.seedReservation(active(resId, V1, USER_A, T0.minusSeconds(60), T0.plus(Duration.ofMinutes(14))), true);

        UUID eventId = UUID.randomUUID();
        var applied = assertInstanceOf(
                ApplyRideStarted.Result.Applied.class,
                rideStartedUseCase.execute(rideStarted(eventId, RIDE_1, V1, USER_A, Optional.of(resId), T0)));

        assertTrue(applied.summary().activeRideMarkerWritten());
        assertEquals(Optional.of(resId), applied.summary().convertedReservationId());
        assertTrue(dispatcher.dispatched().isEmpty());

        var marker = assertInstanceOf(Lookup.Found.class, store.findActiveRide(V1));
        assertEquals(T0.plus(Duration.ofHours(24)), ((ReservationReader.ActiveRideMarker) marker.value()).expiresAt());

        // Duplicado devuelve Duplicate
        assertInstanceOf(
                ApplyRideStarted.Result.Duplicate.class,
                rideStartedUseCase.execute(rideStarted(eventId, RIDE_1, V1, USER_A, Optional.of(resId), T0)));
    }

    @Test
    void convertsOwnHoldEvenIfExpiredAtNowByDelayedDeliveryM1c() {
        ReservationId resId = new ReservationId("res-own-delayed");
        store.seedReservation(
                active(resId, V1, USER_A, T0.minus(Duration.ofMinutes(16)), T0.minus(Duration.ofMinutes(1))), true);

        var applied = assertInstanceOf(
                ApplyRideStarted.Result.Applied.class,
                rideStartedUseCase.execute(rideStarted(
                        UUID.randomUUID(), RIDE_1, V1, USER_A, Optional.of(resId), T0.minus(Duration.ofMinutes(2)))));

        assertEquals(Optional.of(resId), applied.summary().convertedReservationId());
    }

    @Test
    void skipsOwnHoldCreatedMoreThan30sAfterRideStartedN1AndAcceptsAtExact30s() {
        ReservationId resTooLate = new ReservationId("res-late");
        store.seedReservation(active(resTooLate, V1, USER_A, T0.plusSeconds(31), T0.plus(Duration.ofMinutes(15))), true);

        var res1 = assertInstanceOf(
                ApplyRideStarted.Result.Applied.class,
                rideStartedUseCase.execute(rideStarted(UUID.randomUUID(), RIDE_1, V1, USER_A, Optional.empty(), T0)));
        assertEquals(Optional.empty(), res1.summary().convertedReservationId());
        assertFalse(res1.summary().auditWarnings().isEmpty());

        // Exactamente a +30s sí convierte (p. ej. reloj de reservations 30 s adelantado respecto a rides)
        clock.set(T0.plusSeconds(31));
        ReservationId resAt30 = new ReservationId("res-at-30");
        store.seedReservation(active(resAt30, V2, USER_A, T0.plusSeconds(30), T0.plus(Duration.ofMinutes(15))), true);
        var res2 = assertInstanceOf(
                ApplyRideStarted.Result.Applied.class,
                rideStartedUseCase.execute(rideStarted(UUID.randomUUID(), RIDE_2, V2, USER_A, Optional.empty(), T0)));
        assertEquals(Optional.of(resAt30), res2.summary().convertedReservationId());
    }

    @Test
    void composesR2R3bR4AndR5InSingleTransactionForConcurrentRace5A() {
        // B tenía reserva vieja EXPIRED (R5), A tiene reserva activa en V2 (R3b), B tiene reserva activa en V1 (R4)
        ReservationId oldB = new ReservationId("res-old-b");
        ReservationId resAOnV2 = new ReservationId("res-a-v2");
        ReservationId resBOnV1 = new ReservationId("res-b-v1");
        store.seedReservation(
                new ExpiredReservation(
                        new ReservationDetails(
                                oldB, V2, VehicleType.SCOOTER, USER_B, ZONE,
                                new ReservationWindow(T0.minus(Duration.ofMinutes(20)), T0.minus(Duration.ofMinutes(5))), UUID.randomUUID()),
                        2L, T0.minus(Duration.ofMinutes(5))),
                false);
        store.seedReservation(active(resAOnV2, V2, USER_A, T0.minusSeconds(10), T0.plus(Duration.ofMinutes(14))), true);
        store.seedReservation(active(resBOnV1, V1, USER_B, T0.minusSeconds(20), T0.plus(Duration.ofMinutes(14))), true);

        UUID rideCorr = UUID.randomUUID();
        var cmd = new ApplyRideStarted.Command(
                UUID.randomUUID(), RIDE_1, V2, VehicleType.SCOOTER, USER_B, Optional.of(oldB), ZONE, T0, rideCorr);

        var applied = assertInstanceOf(ApplyRideStarted.Result.Applied.class, rideStartedUseCase.execute(cmd));

        assertTrue(applied.summary().activeRideMarkerWritten());
        assertEquals(List.of(resAOnV2, resBOnV1), applied.summary().compensatedReservationIds());
        assertEquals(1, applied.summary().auditWarnings().size());
        assertEquals(2, dispatcher.dispatched().size());

        DomainEvent.ReservationCancelled evtA =
                assertInstanceOf(DomainEvent.ReservationCancelled.class, dispatcher.dispatched().get(0).event());
        assertEquals(rideCorr, dispatcher.dispatched().get(0).correlationId());
        assertEquals(
                Optional.of(CancellationReason.systemCompensationVehicleTaken(RIDE_1)),
                evtA.reason());

        DomainEvent.ReservationCancelled evtB =
                assertInstanceOf(DomainEvent.ReservationCancelled.class, dispatcher.dispatched().get(1).event());
        assertEquals(rideCorr, dispatcher.dispatched().get(1).correlationId());
        assertEquals(
                Optional.of(CancellationReason.systemCompensationAnotherVehicle(RIDE_1)),
                evtB.reason());
    }

    @Test
    void expiresInsteadOfCompensatingWhenHoldAlreadyExpiredBeforeRideStartedM1() {
        UUID origCorrA = UUID.randomUUID();
        UUID origCorrB = UUID.randomUUID();
        ReservationId resA = new ReservationId("res-a-exp");
        ReservationId resB = new ReservationId("res-b-exp");
        Instant expAt = T0; // holdExpiresAt <= startedAt
        store.seedReservation(active(resA, V2, USER_A, T0.minus(Duration.ofMinutes(15)), expAt, origCorrA), true);
        store.seedReservation(active(resB, V1, USER_B, T0.minus(Duration.ofMinutes(15)), expAt, origCorrB), true);

        var applied = assertInstanceOf(
                ApplyRideStarted.Result.Applied.class,
                rideStartedUseCase.execute(rideStarted(UUID.randomUUID(), RIDE_1, V2, USER_B, Optional.empty(), T0)));

        assertTrue(applied.summary().compensatedReservationIds().isEmpty());
        assertEquals(List.of(resA, resB), applied.summary().expiredReservationIds());
        assertEquals(2, dispatcher.dispatched().size());
        assertEquals(origCorrA, dispatcher.dispatched().get(0).correlationId());
        assertEquals(origCorrB, dispatcher.dispatched().get(1).correlationId());
        DomainEvent.ReservationExpired evtA =
                assertInstanceOf(DomainEvent.ReservationExpired.class, dispatcher.dispatched().get(0).event());
        assertEquals(expAt, evtA.expiredAt());
    }

    @Test
    void r4Respects5sClockSkewBoundN2P3() {
        ReservationId resTooLate = new ReservationId("res-v1-later");
        store.seedReservation(active(resTooLate, V1, USER_B, T0.plusSeconds(6), T0.plus(Duration.ofMinutes(15))), true);

        var applied = assertInstanceOf(
                ApplyRideStarted.Result.Applied.class,
                rideStartedUseCase.execute(rideStarted(UUID.randomUUID(), RIDE_1, V2, USER_B, Optional.empty(), T0)));

        assertTrue(applied.summary().compensatedReservationIds().isEmpty());
        assertFalse(applied.summary().auditWarnings().isEmpty());
        assertInstanceOf(
                ActiveReservation.class,
                assertInstanceOf(Lookup.Found.class, store.findById(resTooLate)).value());
    }

    @Test
    void ignoresStaleEventOlderThan7DaysHorizonC1AndOmitsMarkerAfter24hN5() {
        UUID oldEventId = UUID.randomUUID();
        var stale = assertInstanceOf(
                ApplyRideStarted.Result.StaleIgnored.class,
                rideStartedUseCase.execute(rideStarted(
                        oldEventId, RIDE_1, V1, USER_A, Optional.empty(), T0.minus(Duration.ofDays(8)))));
        assertTrue(stale.reason().contains("7d"));
        assertTrue(store.exists(oldEventId));

        // 25h antiguo (< 7 días pero > 24h): NO escribe marcador VEHICLE#RIDE (N5)
        var applied25h = assertInstanceOf(
                ApplyRideStarted.Result.Applied.class,
                rideStartedUseCase.execute(rideStarted(
                        UUID.randomUUID(), RIDE_2, V1, USER_A, Optional.empty(), T0.minus(Duration.ofHours(25)))));
        assertFalse(applied25h.summary().activeRideMarkerWritten());
        assertInstanceOf(Lookup.NotFound.class, store.findActiveRide(V1));
    }

    @Test
    void guardA1SerializesAgainstConcurrentCreateReservationAndCompensatesOnRetry() {
        // Al leer contexto, V1 no tiene hold -> se añade guarda A1. Justo antes del commit aparece res-concurrent de USER_A
        ReservationId concurrentRes = new ReservationId("res-concurrent");
        store.beforeNextApplyRideStarted(() -> store.seedReservation(
                active(concurrentRes, V1, USER_A, T0.minusSeconds(2), T0.plus(Duration.ofMinutes(15))), true));

        var applied = assertInstanceOf(
                ApplyRideStarted.Result.Applied.class,
                rideStartedUseCase.execute(rideStarted(UUID.randomUUID(), RIDE_1, V1, USER_B, Optional.empty(), T0)));

        assertTrue(applied.summary().activeRideMarkerWritten());
        assertEquals(List.of(concurrentRes), applied.summary().compensatedReservationIds());
        assertEquals(1, dispatcher.dispatched().size());
        assertInstanceOf(DomainEvent.ReservationCancelled.class, dispatcher.dispatched().get(0).event());
    }

    @Test
    void activeRideMarkerConflictRetriesWithoutMarkerWhenRideFinishedArrivesInParallel() {
        ReservationId resOwn = new ReservationId("res-own");
        store.seedReservation(active(resOwn, V1, USER_A, T0.minusSeconds(30), T0.plus(Duration.ofMinutes(14))), true);

        // Justo antes del commit llega RideFinished y escribe la lápida RIDE_ENDED#ride-1 (finishedAt posterior a reservedAt)
        store.beforeNextApplyRideStarted(() -> store.seedEndedRide(
                new ReservationReader.EndedRideTombstone(RIDE_1, V1, T0.plusSeconds(120))));

        var applied = assertInstanceOf(
                ApplyRideStarted.Result.Applied.class,
                rideStartedUseCase.execute(rideStarted(
                        UUID.randomUUID(), RIDE_1, V1, USER_A, Optional.of(resOwn), T0)));

        assertFalse(applied.summary().activeRideMarkerWritten());
        assertEquals(Optional.of(resOwn), applied.summary().convertedReservationId());
        assertInstanceOf(Lookup.NotFound.class, store.findActiveRide(V1));
    }

    @Test
    void rideFinishedRemovesOwnMarkerAndPreservesNewerRideMarker() {
        store.seedActiveRide(new ReservationReader.ActiveRideMarker(
                V1, RIDE_1, USER_A, T0, T0.plus(Duration.ofHours(24))));

        UUID finId1 = UUID.randomUUID();
        assertInstanceOf(
                ApplyRideFinished.Result.MarkerReleasedOrAbsent.class,
                rideFinishedUseCase.execute(new ApplyRideFinished.Command(
                        finId1, RIDE_1, V1, T0.plusSeconds(60), UUID.randomUUID())));
        assertInstanceOf(Lookup.NotFound.class, store.findActiveRide(V1));
        assertInstanceOf(Lookup.Found.class, store.findEndedRide(RIDE_1));

        // Sin marcador presente -> también devuelve MarkerReleasedOrAbsent (no miente sobre borrado)
        assertInstanceOf(
                ApplyRideFinished.Result.MarkerReleasedOrAbsent.class,
                rideFinishedUseCase.execute(new ApplyRideFinished.Command(
                        UUID.randomUUID(), new RideId("ride-absent"), V1, T0.plusSeconds(65), UUID.randomUUID())));

        // Duplicado -> Duplicate
        assertInstanceOf(
                ApplyRideFinished.Result.Duplicate.class,
                rideFinishedUseCase.execute(new ApplyRideFinished.Command(
                        finId1, RIDE_1, V1, T0.plusSeconds(60), UUID.randomUUID())));

        // Marcador pertenece a RIDE_2; llega RideFinished tardío de otro viaje -> no borra RIDE_2 pero guarda lápida
        store.seedActiveRide(new ReservationReader.ActiveRideMarker(
                V1, RIDE_2, USER_B, T0.plusSeconds(120), T0.plus(Duration.ofHours(24))));
        RideId oldRide = new RideId("ride-old");
        assertInstanceOf(
                ApplyRideFinished.Result.MarkerOwnedByOtherRide.class,
                rideFinishedUseCase.execute(new ApplyRideFinished.Command(
                        UUID.randomUUID(), oldRide, V1, T0.plusSeconds(10), UUID.randomUUID())));
        assertInstanceOf(Lookup.Found.class, store.findActiveRide(V1));
        assertInstanceOf(Lookup.Found.class, store.findEndedRide(oldRide));
    }

    @Test
    void rulesProduceIdenticalOutcomeWhenEvaluatedInReversedOrderB6() {
        ApplyRideStartedUseCase reversedRulesUseCase = new ApplyRideStartedUseCase(
                store,
                store,
                store,
                dispatcher,
                List.of(
                        new ClosedReservationAuditRule(),
                        new OtherVehicleUserHoldCompensationRule(UUID::randomUUID),
                        new OtherUserVehicleHoldCompensationRule(UUID::randomUUID),
                        new OwnVehicleHoldConversionRule(),
                        new ActiveRideMarkerRule()),
                clock);

        // Escenario 1: R3a aplica sobre res-own (referenciada por el evento) ->
        // aunque R5 y R4 se evalúen ANTES que R3a, R5 no emite aviso falso y R4 no dispara compensación.
        ReservationId ownId = new ReservationId("res-own");
        store.seedReservation(active(ownId, V1, USER_A, T0, T0.plus(Duration.ofMinutes(15))), true);

        clock.advance(Duration.ofSeconds(10));
        var applied = assertInstanceOf(
                ApplyRideStarted.Result.Applied.class,
                reversedRulesUseCase.execute(rideStarted(
                        UUID.randomUUID(), RIDE_1, V1, USER_A, Optional.of(ownId), clock.instant())));

        assertEquals(Optional.of(ownId), applied.summary().convertedReservationId());
        assertTrue(applied.summary().compensatedReservationIds().isEmpty());
        assertTrue(applied.summary().auditWarnings().isEmpty());
        assertTrue(applied.summary().activeRideMarkerWritten());
        assertInstanceOf(
                ConvertedReservation.class,
                assertInstanceOf(Lookup.Found.class, store.findById(ownId)).value());
    }

    @Test
    void retriesHoldStateConflictUpToMaxAttemptsAndFailsWhenExhaustedM5() {
        ReservationId ownId = new ReservationId("res-retry");
        store.seedReservation(active(ownId, V1, USER_A, T0, T0.plus(Duration.ofMinutes(15))), true);

        // 2 HoldStateConflict consecutivos -> reintenta y aplica al 3er intento
        store.failNextApplyRideStartedWithHoldStateConflict(2);
        var applied = assertInstanceOf(
                ApplyRideStarted.Result.Applied.class,
                rideStartedUseCase.execute(rideStarted(
                        UUID.randomUUID(), RIDE_1, V1, USER_A, Optional.of(ownId), T0.plusSeconds(5))));
        assertEquals(Optional.of(ownId), applied.summary().convertedReservationId());

        // MAX_ATTEMPTS HoldStateConflict consecutivos -> lanza IllegalStateException para que SQS reintente sin ACK
        store.failNextApplyRideStartedWithHoldStateConflict(ApplyRideStartedUseCase.MAX_ATTEMPTS);
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalStateException.class,
                () -> rideStartedUseCase.execute(rideStarted(
                        UUID.randomUUID(), RIDE_2, V2, USER_B, Optional.empty(), T0.plusSeconds(10))));
    }

    private static ActiveReservation active(
            ReservationId resId, VehicleId vehId, UserId usrId, Instant reservedAt, Instant expiresAt) {
        return active(resId, vehId, usrId, reservedAt, expiresAt, UUID.randomUUID());
    }

    private static ActiveReservation active(
            ReservationId resId, VehicleId vehId, UserId usrId, Instant reservedAt, Instant expiresAt, UUID originCorr) {
        return new ActiveReservation(
                new ReservationDetails(
                        resId, vehId, VehicleType.SCOOTER, usrId, ZONE,
                        new ReservationWindow(reservedAt, expiresAt), originCorr),
                1L);
    }

    private static ApplyRideStarted.Command rideStarted(
            UUID eventId, RideId rideId, VehicleId vehicleId, UserId userId, Optional<ReservationId> resId, Instant startedAt) {
        return new ApplyRideStarted.Command(
                eventId, rideId, vehicleId, VehicleType.SCOOTER, userId, resId, ZONE, startedAt, UUID.randomUUID());
    }
}
