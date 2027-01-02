package com.urbanmove.reservations.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.access.RoleSet;
import com.urbanmove.reservations.architecture.model.access.ServiceId;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.DomainEvent;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationDetails;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationWindow;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.model.vehicle.hold.ActiveHold;
import com.urbanmove.reservations.architecture.ports.in.expiration.ExpireReservations;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.usecases.expiration.ExpireReservationsUseCase;
import com.urbanmove.reservations.architecture.usecases.expiration.SweepBudget;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Tests unitarios de `ExpireReservationsUseCase` (M3 determinista, M4 presupuesto 2 s y BrokenHoldInvariant, P1). */
final class ExpireReservationsUseCaseTest {

    private static final Instant T0 = Instant.parse("2026-11-15T09:00:00.000Z");
    private static final Caller SERVICE_ADMIN =
            new Caller.Service(new ServiceId("svc-reservation-expiration"), RoleSet.of(Role.ADMIN));
    private static final Caller USER_CALLER =
            new Caller.Human(new UserId("usr-0001"), RoleSet.of(Role.USER));

    private MutableClock clock;
    private InMemoryReservationsStore store;
    private RecordingEventDispatcher dispatcher;
    private ExpireReservationsUseCase useCase;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(T0.plus(Duration.ofMinutes(20)));
        store = new InMemoryReservationsStore();
        dispatcher = new RecordingEventDispatcher();
        useCase = new ExpireReservationsUseCase(
                store, store, dispatcher, UUID::randomUUID, clock, SweepBudget.standard());
    }

    @Test
    void acceptsServiceAdminAndRejectsNonAdmin() {
        assertInstanceOf(
                ExpireReservations.Result.Forbidden.class,
                useCase.execute(new ExpireReservations.Command(USER_CALLER, 50)));

        var completed = assertInstanceOf(
                ExpireReservations.Result.Completed.class,
                useCase.execute(new ExpireReservations.Command(SERVICE_ADMIN, 50)));
        assertEquals(0, completed.summary().expiredCount());
        assertFalse(completed.summary().hasMore());
    }

    @Test
    void expiresUpToMaxBatchSizeWithDeterministicExpiredAtAndOriginCorrelationIdM3() {
        UUID corr1 = UUID.randomUUID();
        UUID corr2 = UUID.randomUUID();
        Instant expiresAt1 = T0.plus(Duration.ofMinutes(15));
        Instant expiresAt2 = T0.plus(Duration.ofMinutes(16));
        Instant expiresAt3 = T0.plus(Duration.ofMinutes(17));

        store.seedReservation(active("res-1", "veh-1", "usr-1", expiresAt1, corr1), true);
        store.seedReservation(active("res-2", "veh-2", "usr-2", expiresAt2, corr2), true);
        store.seedReservation(active("res-3", "veh-3", "usr-3", expiresAt3, UUID.randomUUID()), true);
        // Una reserva futura no vencida no debe tocarse
        store.seedReservation(active("res-future", "veh-4", "usr-4", T0.plus(Duration.ofMinutes(30)), UUID.randomUUID()), true);

        var batch1 = assertInstanceOf(
                ExpireReservations.Result.Completed.class,
                useCase.execute(new ExpireReservations.Command(SERVICE_ADMIN, 2))).summary();
        assertEquals(2, batch1.expiredCount());
        assertTrue(batch1.hasMore());
        assertEquals(2, dispatcher.dispatched().size());
        assertEquals(corr1, dispatcher.dispatched().get(0).correlationId());
        assertEquals(corr2, dispatcher.dispatched().get(1).correlationId());
        DomainEvent.ReservationExpired evt1 =
                assertInstanceOf(DomainEvent.ReservationExpired.class, dispatcher.dispatched().get(0).event());
        assertEquals(expiresAt1, evt1.expiredAt());

        var stored1 = assertInstanceOf(Lookup.Found.class, store.findById(new ReservationId("res-1")));
        ExpiredReservation exp1 = assertInstanceOf(ExpiredReservation.class, stored1.value());
        assertEquals(expiresAt1, exp1.expiredAt());

        // Segundo barrido cierra la tercera y devuelve hasMore = false
        var batch2 = assertInstanceOf(
                ExpireReservations.Result.Completed.class,
                useCase.execute(new ExpireReservations.Command(SERVICE_ADMIN, 2))).summary();
        assertEquals(1, batch2.expiredCount());
        assertFalse(batch2.hasMore());
    }

    @Test
    void skipsBrokenHoldInvariantWithoutFailingBatchAndSelfRepairsMissingHoldM4P1() {
        Instant exp = T0.plus(Duration.ofMinutes(15));
        // res-broken: su VEHICLE#HOLD apunta a otra reserva distinta -> BrokenHoldInvariant
        store.seedReservation(active("res-broken", "veh-1", "usr-1", exp, UUID.randomUUID()), false);
        store.seedVehicleHold(new ActiveHold(
                new VehicleId("veh-1"), new ReservationId("res-other"), new UserId("usr-other"), exp.plusSeconds(600)));
        // res-missing-hold: no tiene HOLD -> P1 autorrepara y cierra
        store.seedReservation(active("res-missing-hold", "veh-2", "usr-2", exp.plusSeconds(1), UUID.randomUUID()), false);

        var summary = assertInstanceOf(
                ExpireReservations.Result.Completed.class,
                useCase.execute(new ExpireReservations.Command(SERVICE_ADMIN, 50))).summary();

        assertEquals(1, summary.expiredCount());
        assertEquals(new ReservationId("res-missing-hold"), summary.reservationIds().get(0));
        assertInstanceOf(
                ActiveReservation.class,
                assertInstanceOf(Lookup.Found.class, store.findById(new ReservationId("res-broken"))).value());
        assertInstanceOf(
                ExpiredReservation.class,
                assertInstanceOf(Lookup.Found.class, store.findById(new ReservationId("res-missing-hold"))).value());
    }

    @Test
    void stopsWhenTwoSecondTimeBudgetIsExhaustedM4() {
        Instant exp = T0.plus(Duration.ofMinutes(15));
        for (int i = 1; i <= 5; i++) {
            store.seedReservation(active("res-" + i, "veh-" + i, "usr-" + i, exp.plusSeconds(i), UUID.randomUUID()), true);
        }
        // Cada TX-EXP tarda 1.1 s -> tras 2 reservas se alcanzan 2.2 s >= 2 s y para con hasMore=true
        store.onEachExpire(() -> clock.advance(Duration.ofMillis(1100)));

        var summary = assertInstanceOf(
                ExpireReservations.Result.Completed.class,
                useCase.execute(new ExpireReservations.Command(SERVICE_ADMIN, 50))).summary();

        assertEquals(2, summary.expiredCount());
        assertTrue(summary.hasMore());
    }

    @Test
    void stopsWhenCandidateCapIsReached() {
        Instant exp = T0.plus(Duration.ofMinutes(15));
        // 5 reservas con BrokenHoldInvariant (se omiten) y maxBatchSize = 1 -> examina 3 (= 1*3) y para con hasMore=true
        for (int i = 1; i <= 5; i++) {
            store.seedReservation(active("res-" + i, "veh-" + i, "usr-" + i, exp.plusSeconds(i), UUID.randomUUID()), false);
            store.seedVehicleHold(new ActiveHold(
                    new VehicleId("veh-" + i),
                    new ReservationId("res-other-" + i),
                    new UserId("usr-other"),
                    exp.plusSeconds(600)));
        }

        var summary = assertInstanceOf(
                ExpireReservations.Result.Completed.class,
                useCase.execute(new ExpireReservations.Command(SERVICE_ADMIN, 1))).summary();

        assertEquals(0, summary.expiredCount());
        assertTrue(summary.hasMore());
    }

    @Test
    void quarantinesBrokenHoldInvariantsSo150PlusBrokenCandidatesNeverStallSweep() {
        Instant exp = T0.plus(Duration.ofMinutes(15));
        int brokenCount = 155;
        for (int i = 0; i < brokenCount; i++) {
            String id = String.format("res-broken-%03d", i);
            String veh = String.format("veh-broken-%03d", i);
            store.seedReservation(active(id, veh, "usr-b-" + i, exp.plusMillis(i), UUID.randomUUID()), false);
            store.seedVehicleHold(new ActiveHold(
                    new VehicleId(veh), new ReservationId("res-other-" + i), new UserId("usr-other"), exp.plusSeconds(600)));
        }
        // 3 reservas válidas al final de la cola, detrás de las 155 rotas
        for (int i = 0; i < 3; i++) {
            String id = "res-valid-" + i;
            store.seedReservation(
                    active(id, "veh-valid-" + i, "usr-v-" + i, exp.plusSeconds(10 + i), UUID.randomUUID()), true);
        }

        int totalExpired = 0;
        int ticks = 0;
        boolean hasMore;
        do {
            var summary = assertInstanceOf(
                    ExpireReservations.Result.Completed.class,
                    useCase.execute(new ExpireReservations.Command(SERVICE_ADMIN, 50))).summary();
            totalExpired += summary.expiredCount();
            hasMore = summary.hasMore();
            ticks++;
            assertTrue(ticks <= 10, "Sweep stalled on broken hold invariants");
        } while (hasMore);

        assertEquals(3, totalExpired);
        assertEquals(3, dispatcher.dispatched().size());
        for (int i = 0; i < brokenCount; i++) {
            ReservationId id = new ReservationId(String.format("res-broken-%03d", i));
            assertTrue(store.isQuarantined(id), "Expected broken hold to be quarantined: " + id);
            assertInstanceOf(
                    ActiveReservation.class,
                    assertInstanceOf(Lookup.Found.class, store.findById(id)).value());
        }
    }

    @Test
    void worstCaseSweepStaysStrictlyBelowDeadlineAndLambdaHttpTimeout() {
        Instant exp = T0.plus(Duration.ofMinutes(15));
        for (int i = 0; i < 20; i++) {
            store.seedReservation(
                    active(String.format("res-slow-%02d", i), "veh-s-" + i, "usr-s-" + i, exp.plusSeconds(i), UUID.randomUUID()),
                    true);
        }
        // Simula el peor caso en cada operación: query = 400 ms, TX + dispatch = 800 ms
        store.onEachCandidateQuery(() -> clock.advance(SweepBudget.DEFAULT_WORST_CASE_PER_PAGE));
        store.onEachExpire(() -> clock.advance(SweepBudget.DEFAULT_WORST_CASE_PER_CANDIDATE));

        Instant started = clock.instant();
        var summary = assertInstanceOf(
                ExpireReservations.Result.Completed.class,
                useCase.execute(new ExpireReservations.Command(SERVICE_ADMIN, 50))).summary();
        Duration elapsed = Duration.between(started, clock.instant());

        assertTrue(summary.hasMore());
        assertTrue(
                elapsed.compareTo(SweepBudget.DEFAULT_TIME_BUDGET) <= 0,
                "Elapsed " + elapsed + " exceeded server deadline " + SweepBudget.DEFAULT_TIME_BUDGET);
        assertTrue(
                elapsed.compareTo(Duration.ofMillis(3_000)) < 0,
                "Elapsed " + elapsed + " must stay strictly below Lambda HTTP_TIMEOUT (3000 ms)");
    }

    private static ActiveReservation active(
            String resId, String vehId, String usrId, Instant expiresAt, UUID corrId) {
        return new ActiveReservation(
                new ReservationDetails(
                        new ReservationId(resId), new VehicleId(vehId), VehicleType.BIKE, new UserId(usrId), new ZoneId("tafira"),
                        new ReservationWindow(T0, expiresAt), corrId),
                1L);
    }
}
