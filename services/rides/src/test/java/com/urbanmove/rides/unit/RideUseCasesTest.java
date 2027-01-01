package com.urbanmove.rides.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.rides.architecture.model.access.Caller;
import com.urbanmove.rides.architecture.model.access.Role;
import com.urbanmove.rides.architecture.model.access.RoleSet;
import com.urbanmove.rides.architecture.model.access.ServiceId;
import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.PageRequest;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.RideFilter;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.ActiveRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.DomainEvent;
import com.urbanmove.rides.architecture.model.ride.lifecycle.FinishedRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.Ride;
import com.urbanmove.rides.architecture.model.ride.pricing.Money;
import com.urbanmove.rides.architecture.model.ride.pricing.PerMinutePricingStrategy;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleState;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import com.urbanmove.rides.architecture.ports.in.ride.FinishRide;
import com.urbanmove.rides.architecture.ports.in.ride.GetRide;
import com.urbanmove.rides.architecture.ports.in.ride.ListRides;
import com.urbanmove.rides.architecture.ports.in.ride.StartRide;
import com.urbanmove.rides.architecture.ports.out.availability.AvailabilityCatalog;
import com.urbanmove.rides.architecture.ports.out.reservations.ReservationsCatalog;
import com.urbanmove.rides.architecture.usecases.ride.GetRideUseCase;
import com.urbanmove.rides.architecture.usecases.ride.ListRidesUseCase;
import com.urbanmove.rides.architecture.usecases.ride.finish.FinishRideUseCase;
import com.urbanmove.rides.architecture.usecases.ride.start.StartRideUseCase;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Pruebas unitarias puras de todos los casos de uso de `rides` con dobles en memoria. */
final class RideUseCasesTest {

    private static final Instant T0 = Instant.parse("2026-11-15T09:05:00.000Z");
    private static final Caller.Human USER_1 = new Caller.Human(new UserId("usr-0001"), RoleSet.of(Role.USER));
    private static final Caller.Human USER_2 = new Caller.Human(new UserId("usr-0002"), RoleSet.of(Role.USER));
    private static final Caller.Human MAINT =
            new Caller.Human(new UserId("usr-maint"), RoleSet.of(Role.MAINTENANCE));
    private static final Caller.Human ADMIN = new Caller.Human(new UserId("usr-admin"), RoleSet.of(Role.ADMIN));
    private static final Caller.Service SERVICE_ADMIN =
            new Caller.Service(new ServiceId("svc-reservation-expiration"), RoleSet.of(Role.ADMIN));
    private static final VehicleId VEH_1 = new VehicleId("veh-0042");
    private static final VehicleId VEH_2 = new VehicleId("veh-0018");
    private static final ZoneId TAFIRA = new ZoneId("tafira");
    private static final ZoneId MESA = new ZoneId("mesa-y-lopez");
    private static final RideFilter ANY_RIDE = ridesIn(Set.of());
    private static final RideFilter ACTIVE_RIDES = ridesIn(Set.of(RideFilter.State.ACTIVE));
    private static final RideFilter FINISHED_RIDES = ridesIn(Set.of(RideFilter.State.FINISHED));
    private static final PageRequest FIRST_PAGE = new PageRequest(10, Optional.empty());

    private InMemoryRidesStore store;
    private FakeCatalogs catalogs;
    private RecordingEventDispatcher events;
    private MutableClock clock;
    private StartRideUseCase startRide;
    private FinishRideUseCase finishRide;
    private GetRideUseCase getRide;
    private ListRidesUseCase listRides;

    @BeforeEach
    void setUp() {
        store = new InMemoryRidesStore();
        catalogs = new FakeCatalogs();
        events = new RecordingEventDispatcher();
        clock = new MutableClock(T0);
        startRide = new StartRideUseCase(
                store, store, store, catalogs, catalogs, events, clock, UUID::randomUUID);
        finishRide = new FinishRideUseCase(
                store, store, store, catalogs, PerMinutePricingStrategy.standard(), events, clock, UUID::randomUUID);
        getRide = new GetRideUseCase(store);
        listRides = new ListRidesUseCase(store);

        catalogs.addZone(TAFIRA);
        catalogs.addZone(MESA);
        catalogs.putVehicle(VEH_1, new AvailabilityCatalog.VehicleCheckResult.Usable(
                VehicleState.AVAILABLE, VehicleType.SCOOTER, TAFIRA));
        catalogs.putVehicle(VEH_2, new AvailabilityCatalog.VehicleCheckResult.Usable(
                VehicleState.AVAILABLE, VehicleType.BIKE, MESA));
    }

    @Test
    void startWithValidReservationAcceptsReservedAndAvailable() {
        ReservationId resId = new ReservationId("res-0123");
        catalogs.putReservation(resId, new ReservationsCatalog.ReservationLookupResult.Found(
                resId, USER_1.userId(), VEH_1, "ACTIVE"));
        catalogs.putVehicle(VEH_1, new AvailabilityCatalog.VehicleCheckResult.Usable(
                VehicleState.RESERVED, VehicleType.SCOOTER, TAFIRA));

        var outcome = assertInstanceOf(
                StartRide.Outcome.Started.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.of(resId), UUID.randomUUID(), UUID.randomUUID())));

        assertEquals(Optional.of(resId), outcome.ride().reservationId());
        assertEquals(1, events.dispatched().size());
        assertInstanceOf(DomainEvent.RideStarted.class, events.dispatched().getFirst().event());
    }

    @Test
    void startWithoutReservationAutoLinksOwnHold() {
        ReservationId ownRes = new ReservationId("res-own-1");
        catalogs.putHold(VEH_1, new ReservationsCatalog.VehicleHoldLookupResult.HeldByRequester(ownRes));
        catalogs.putVehicle(VEH_1, new AvailabilityCatalog.VehicleCheckResult.Usable(
                VehicleState.RESERVED, VehicleType.SCOOTER, TAFIRA));

        var outcome = assertInstanceOf(
                StartRide.Outcome.Started.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));

        assertEquals(Optional.of(ownRes), outcome.ride().reservationId());
    }

    @Test
    void startWithoutReservationRejectsVehicleHeldByAnotherOrStaleReserved() {
        catalogs.putHold(VEH_1, new ReservationsCatalog.VehicleHoldLookupResult.HeldByAnother());
        var heldConflict = assertInstanceOf(
                StartRide.Outcome.VehicleNotAvailable.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));
        assertEquals(Optional.of(VehicleState.RESERVED), heldConflict.currentState());
        assertEquals(0, catalogs.checkVehicleCalls.get());

        catalogs.putHold(VEH_1, new ReservationsCatalog.VehicleHoldLookupResult.Free());
        catalogs.putVehicle(VEH_1, new AvailabilityCatalog.VehicleCheckResult.Usable(
                VehicleState.RESERVED, VehicleType.SCOOTER, TAFIRA));
        var staleConflict = assertInstanceOf(
                StartRide.Outcome.VehicleNotAvailable.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));
        assertEquals(Optional.of(VehicleState.RESERVED), staleConflict.currentState());
    }

    @Test
    void startRejectsOtherUsersReservationOrNonActiveOrMismatchedVehicle() {
        ReservationId otherRes = new ReservationId("res-other");
        catalogs.putReservation(otherRes, new ReservationsCatalog.ReservationLookupResult.Found(
                otherRes, USER_2.userId(), VEH_1, "ACTIVE"));
        assertInstanceOf(
                StartRide.Outcome.ReservationForbidden.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.of(otherRes), UUID.randomUUID(), UUID.randomUUID())));

        ReservationId expiredRes = new ReservationId("res-exp");
        catalogs.putReservation(expiredRes, new ReservationsCatalog.ReservationLookupResult.Found(
                expiredRes, USER_1.userId(), VEH_1, "EXPIRED"));
        var notActive = assertInstanceOf(
                StartRide.Outcome.ReservationNotActive.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.of(expiredRes), UUID.randomUUID(), UUID.randomUUID())));
        assertEquals("EXPIRED", notActive.currentState());

        ReservationId wrongVehRes = new ReservationId("res-wrong-veh");
        catalogs.putReservation(wrongVehRes, new ReservationsCatalog.ReservationLookupResult.Found(
                wrongVehRes, USER_1.userId(), VEH_2, "ACTIVE"));
        assertInstanceOf(
                StartRide.Outcome.ReservationVehicleMismatch.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.of(wrongVehRes), UUID.randomUUID(), UUID.randomUUID())));
    }

    @Test
    void idempotencyReplayShortCircuitsBeforeCallingDependenciesEvenAfterFinish() {
        UUID startKey = UUID.randomUUID();
        var started = assertInstanceOf(
                StartRide.Outcome.Started.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.empty(), startKey, UUID.randomUUID())));

        // Finalizar el viaje para comprobar que la repetición sigue devolviendo 200 con el viaje actual
        clock.advance(Duration.ofSeconds(1350));
        assertInstanceOf(
                FinishRide.Outcome.Finished.class,
                finishRide.execute(new FinishRide.Command(
                        USER_1, started.ride().rideId(), MESA, Optional.of(new DistanceKm(new BigDecimal("6.4"))),
                        UUID.randomUUID(), UUID.randomUUID())));

        catalogs.resetCounters();
        catalogs.setReservationsUnavailable(true);
        catalogs.setAvailabilityUnavailable(true);

        var replay = assertInstanceOf(
                StartRide.Outcome.AlreadyStarted.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.empty(), startKey, UUID.randomUUID())));
        assertInstanceOf(FinishedRide.class, replay.ride());
        assertEquals(0, catalogs.getVehicleHoldCalls.get());
        assertEquals(0, catalogs.checkVehicleCalls.get());

        // Misma clave con otro vehículo -> 409 idempotency-key-reused
        assertInstanceOf(
                StartRide.Outcome.IdempotencyKeyReused.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_2, Optional.empty(), startKey, UUID.randomUUID())));
    }

    @Test
    void enforcesUniqueActiveRidePerUserAndPerVehicle() {
        var first = assertInstanceOf(
                StartRide.Outcome.Started.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));

        var secondUserSameVehicle = assertInstanceOf(
                StartRide.Outcome.VehicleNotAvailable.class,
                startRide.execute(new StartRide.Command(
                        USER_2, VEH_1, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));
        assertEquals(Optional.of(VehicleState.IN_USE), secondUserSameVehicle.currentState());

        var sameUserSecondVehicle = assertInstanceOf(
                StartRide.Outcome.ActiveRideExists.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_2, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));
        assertEquals(Optional.of(first.ride().rideId()), sameUserSecondVehicle.existingRideId());
    }

    @Test
    void adminCanFinishAbandonedRideAndUnlockUserAndVehicle() {
        var started = assertInstanceOf(
                StartRide.Outcome.Started.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));

        // Otro usuario no puede cerrarlo
        assertInstanceOf(
                FinishRide.Outcome.Forbidden.class,
                finishRide.execute(new FinishRide.Command(
                        USER_2, started.ride().rideId(), MESA, Optional.empty(),
                        UUID.randomUUID(), UUID.randomUUID())));

        // Zona desconocida -> 400
        assertInstanceOf(
                FinishRide.Outcome.InvalidDestinationZone.class,
                finishRide.execute(new FinishRide.Command(
                        ADMIN, started.ride().rideId(), new ZoneId("zona-inexistente"), Optional.empty(),
                        UUID.randomUUID(), UUID.randomUUID())));

        // Admin cierra el viaje abandonado
        clock.advance(Duration.ofSeconds(1350));
        UUID finishKey = UUID.randomUUID();
        var finished = assertInstanceOf(
                FinishRide.Outcome.Finished.class,
                finishRide.execute(new FinishRide.Command(
                        ADMIN, started.ride().rideId(), MESA, Optional.of(new DistanceKm(new BigDecimal("6.4"))),
                        finishKey, UUID.randomUUID())));
        assertEquals(new BigDecimal("4.91"), finished.ride().preliminaryCost().amount());

        // Repetición idempotente de finish sin llamar a zones
        catalogs.resetCounters();
        catalogs.setZonesUnavailable(true);
        assertInstanceOf(
                FinishRide.Outcome.AlreadyFinished.class,
                finishRide.execute(new FinishRide.Command(
                        ADMIN, started.ride().rideId(), MESA, Optional.of(new DistanceKm(new BigDecimal("6.4"))),
                        finishKey, UUID.randomUUID())));
        assertEquals(0, catalogs.checkZoneCalls.get());

        // Usuario y vehículo quedaron liberados
        assertInstanceOf(
                StartRide.Outcome.Started.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));
    }

    @Test
    void finishUsesTheInjectedPricingStrategy() {
        var started = assertInstanceOf(
                StartRide.Outcome.Started.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));
        FinishRideUseCase freeRides = new FinishRideUseCase(
                store, store, store, catalogs, (_, _) -> new Money(BigDecimal.ZERO),
                events, clock, UUID::randomUUID);
        clock.advance(Duration.ofSeconds(600));

        var finished = assertInstanceOf(
                FinishRide.Outcome.Finished.class,
                freeRides.execute(new FinishRide.Command(
                        USER_1, started.ride().rideId(), MESA, Optional.empty(),
                        UUID.randomUUID(), UUID.randomUUID())));

        assertEquals(new BigDecimal("0.00"), finished.ride().preliminaryCost().amount());
    }

    @Test
    void dependencyFailuresReturnDependencyUnavailable() {
        catalogs.setReservationsUnavailable(true);
        var resDown = assertInstanceOf(
                StartRide.Outcome.DependencyUnavailable.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));
        assertEquals("reservations", resDown.service());

        catalogs.setReservationsUnavailable(false);
        catalogs.setAvailabilityUnavailable(true);
        var avDown = assertInstanceOf(
                StartRide.Outcome.DependencyUnavailable.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));
        assertEquals("availability", avDown.service());

        catalogs.setAvailabilityUnavailable(false);
        var started = assertInstanceOf(
                StartRide.Outcome.Started.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));

        catalogs.setZonesUnavailable(true);
        var zonesDown = assertInstanceOf(
                FinishRide.Outcome.DependencyUnavailable.class,
                finishRide.execute(new FinishRide.Command(
                        USER_1, started.ride().rideId(), MESA, Optional.empty(),
                        UUID.randomUUID(), UUID.randomUUID())));
        assertEquals("zones", zonesDown.service());
    }

    @Test
    void getAndListRespectRoleAuthorizationAndFilters() {
        var r1 = assertInstanceOf(
                StartRide.Outcome.Started.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_1, Optional.empty(), UUID.randomUUID(), UUID.randomUUID()))).ride();
        clock.advance(Duration.ofSeconds(60));
        var r2 = assertInstanceOf(
                StartRide.Outcome.Started.class,
                startRide.execute(new StartRide.Command(
                        USER_2, VEH_2, Optional.empty(), UUID.randomUUID(), UUID.randomUUID()))).ride();

        assertInstanceOf(GetRide.Outcome.Found.class, getRide.execute(new GetRide.Query(USER_1, r1.rideId())));
        assertInstanceOf(GetRide.Outcome.Forbidden.class, getRide.execute(new GetRide.Query(USER_1, r2.rideId())));
        assertInstanceOf(GetRide.Outcome.Found.class, getRide.execute(new GetRide.Query(MAINT, r2.rideId())));
        assertInstanceOf(GetRide.Outcome.Found.class, getRide.execute(new GetRide.Query(ADMIN, r1.rideId())));

        // user1 no puede consultar userId ajeno
        assertInstanceOf(
                ListRides.Outcome.Forbidden.class,
                listRides.execute(new ListRides.Query(USER_1, ANY_RIDE.withUser(USER_2.userId()), FIRST_PAGE)));

        // user1 ve solo sus viajes
        var own = assertInstanceOf(
                ListRides.Outcome.Listed.class,
                listRides.execute(new ListRides.Query(USER_1, ANY_RIDE, FIRST_PAGE)));
        assertEquals(1, own.page().items().size());
        assertEquals(r1.rideId(), own.page().items().getFirst().rideId());

        // limitarlo a sus viajes conserva el resto de filtros
        var ownFinished = assertInstanceOf(
                ListRides.Outcome.Listed.class,
                listRides.execute(new ListRides.Query(USER_1, FINISHED_RIDES, FIRST_PAGE)));
        assertTrue(ownFinished.page().items().isEmpty());

        // maintenance ve todos los activos ordenados más reciente primero
        var all = assertInstanceOf(
                ListRides.Outcome.Listed.class,
                listRides.execute(new ListRides.Query(MAINT, ACTIVE_RIDES, FIRST_PAGE)));
        assertEquals(2, all.page().items().size());
        assertEquals(r2.rideId(), all.page().items().get(0).rideId());
        assertTrue(all.page().nextCursor().isEmpty());
    }

    @Test
    void startRereadsStateAfterExhaustedConflictInsteadOfReportingGenericConflict() {
        // La misma petición (misma clave) ganó en paralelo -> se devuelve su viaje
        UUID sharedKey = UUID.randomUUID();
        StartRide.Command duplicated = new StartRide.Command(
                USER_1, VEH_1, Optional.empty(), sharedKey, UUID.randomUUID());
        store.loseNextWriteTo(() -> startRide.execute(duplicated));
        var replay = assertInstanceOf(StartRide.Outcome.AlreadyStarted.class, startRide.execute(duplicated));

        // Otro usuario intenta el mismo vehículo, que quedó en uso
        store.loseNextWriteTo(() -> { });
        var vehicleTaken = assertInstanceOf(
                StartRide.Outcome.VehicleNotAvailable.class,
                startRide.execute(new StartRide.Command(
                        USER_2, VEH_1, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));
        assertEquals(Optional.of(VehicleState.IN_USE), vehicleTaken.currentState());

        // El mismo usuario intenta otro vehículo con un viaje ya activo
        store.loseNextWriteTo(() -> { });
        var userBusy = assertInstanceOf(
                StartRide.Outcome.ActiveRideExists.class,
                startRide.execute(new StartRide.Command(
                        USER_1, VEH_2, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));
        assertEquals(Optional.of(replay.ride().rideId()), userBusy.existingRideId());

        // Sin causa identificable -> conflicto genérico reintentable
        store.loseNextWriteTo(() -> { });
        assertInstanceOf(
                StartRide.Outcome.ConcurrentConflict.class,
                startRide.execute(new StartRide.Command(
                        USER_2, VEH_2, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())));
    }

    @Test
    void finishRereadsStateAfterExhaustedConflictInsteadOfReportingGenericConflict() {
        ActiveRide ride = startFor(USER_1, VEH_1);

        // Sin causa identificable -> conflicto genérico y el viaje sigue activo
        store.loseNextWriteTo(() -> { });
        assertInstanceOf(
                FinishRide.Outcome.ConcurrentConflict.class, finishRide.execute(finishCommand(USER_1, ride)));

        // La misma petición (misma clave) ganó en paralelo -> se devuelve el viaje finalizado
        FinishRide.Command duplicated = finishCommand(USER_1, ride);
        store.loseNextWriteTo(() -> finishRide.execute(duplicated));
        assertInstanceOf(FinishRide.Outcome.AlreadyFinished.class, finishRide.execute(duplicated));

        // Un admin lo cerró en paralelo con otra clave -> transición ilegal desde FINISHED
        ActiveRide second = startFor(USER_1, VEH_1);
        store.loseNextWriteTo(() -> finishRide.execute(finishCommand(ADMIN, second)));
        var alreadyClosed = assertInstanceOf(
                FinishRide.Outcome.InvalidStateTransition.class, finishRide.execute(finishCommand(USER_1, second)));
        assertEquals("FINISHED", alreadyClosed.currentState());
    }

    @Test
    void serviceTokensAreForbiddenEvenWithAdminRole() {
        ActiveRide ride = startFor(USER_1, VEH_1);

        assertInstanceOf(
                GetRide.Outcome.Forbidden.class, getRide.execute(new GetRide.Query(SERVICE_ADMIN, ride.rideId())));
        assertInstanceOf(
                ListRides.Outcome.Forbidden.class,
                listRides.execute(new ListRides.Query(SERVICE_ADMIN, ANY_RIDE, FIRST_PAGE)));
        assertInstanceOf(
                FinishRide.Outcome.Forbidden.class, finishRide.execute(finishCommand(SERVICE_ADMIN, ride)));
        assertInstanceOf(
                ActiveRide.class,
                assertInstanceOf(GetRide.Outcome.Found.class, getRide.execute(new GetRide.Query(USER_1, ride.rideId())))
                        .ride());
    }

    private static RideFilter ridesIn(Set<RideFilter.State> states) {
        return new RideFilter(states, Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
    }

    private ActiveRide startFor(Caller.Human user, VehicleId vehicleId) {
        return assertInstanceOf(
                        StartRide.Outcome.Started.class,
                        startRide.execute(new StartRide.Command(
                                user, vehicleId, Optional.empty(), UUID.randomUUID(), UUID.randomUUID())))
                .ride();
    }

    private static FinishRide.Command finishCommand(Caller caller, Ride ride) {
        return new FinishRide.Command(
                caller, ride.rideId(), MESA, Optional.empty(), UUID.randomUUID(), UUID.randomUUID());
    }
}
