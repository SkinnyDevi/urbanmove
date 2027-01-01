package com.urbanmove.reservations.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.access.RoleSet;
import com.urbanmove.reservations.architecture.model.access.ServiceId;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.PageRequest;
import com.urbanmove.reservations.architecture.model.reservation.ReservationFilter;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ConvertedReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.DomainEvent;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationDetails;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationWindow;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleState;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.model.vehicle.hold.ActiveHold;
import com.urbanmove.reservations.architecture.ports.in.reservation.CancelReservation;
import com.urbanmove.reservations.architecture.ports.in.reservation.CreateReservation;
import com.urbanmove.reservations.architecture.ports.in.reservation.GetReservation;
import com.urbanmove.reservations.architecture.ports.in.reservation.GetVehicleHold;
import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.usecases.reservation.GetReservationUseCase;
import com.urbanmove.reservations.architecture.usecases.reservation.GetVehicleHoldUseCase;
import com.urbanmove.reservations.architecture.usecases.reservation.ListReservationsUseCase;
import com.urbanmove.reservations.architecture.usecases.reservation.cancel.CancelReservationUseCase;
import com.urbanmove.reservations.architecture.usecases.reservation.create.CreateReservationUseCase;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Tests unitarios de los 5 casos de uso de `reservation/` usando fakes Liskov en memoria. */
final class ReservationUseCasesTest {

    private static final Instant T0 = Instant.parse("2026-11-15T09:00:00.000Z");
    private static final UserId USER_A = new UserId("usr-a");
    private static final UserId USER_B = new UserId("usr-b");
    private static final Caller CALLER_A = new Caller.Human(USER_A, RoleSet.of(Role.USER));
    private static final Caller CALLER_B = new Caller.Human(USER_B, RoleSet.of(Role.USER));
    private static final Caller CALLER_MAINT = new Caller.Human(new UserId("usr-mnt"), RoleSet.of(Role.MAINTENANCE));
    private static final Caller CALLER_ADMIN = new Caller.Human(new UserId("usr-adm"), RoleSet.of(Role.ADMIN));
    private static final Caller CALLER_SVC_USER = new Caller.Service(new ServiceId("svc-test"), RoleSet.of(Role.USER));
    private static final VehicleId VEH_1 = new VehicleId("veh-0001");
    private static final VehicleId VEH_2 = new VehicleId("veh-0002");
    private static final ZoneId ZONE = new ZoneId("tafira");

    private MutableClock clock;
    private InMemoryReservationsStore store;
    private FakeAvailabilityCatalog availability;
    private RecordingEventDispatcher dispatcher;
    private AtomicInteger seq;

    private CreateReservationUseCase createUseCase;
    private CancelReservationUseCase cancelUseCase;
    private GetReservationUseCase getUseCase;
    private GetVehicleHoldUseCase holdUseCase;
    private ListReservationsUseCase listUseCase;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(T0);
        store = new InMemoryReservationsStore();
        availability = new FakeAvailabilityCatalog();
        availability.putAvailable(VEH_1, VehicleType.SCOOTER, ZONE);
        availability.putAvailable(VEH_2, VehicleType.BIKE, ZONE);
        dispatcher = new RecordingEventDispatcher();
        seq = new AtomicInteger(1);

        createUseCase = new CreateReservationUseCase(
                store,
                store,
                store,
                store,
                availability,
                dispatcher,
                () -> new ReservationId("res-" + seq.getAndIncrement()),
                UUID::randomUUID,
                clock,
                Duration.ofMinutes(15));
        cancelUseCase = new CancelReservationUseCase(
                store, store, store, store, dispatcher, UUID::randomUUID, clock);
        getUseCase = new GetReservationUseCase(store, clock);
        holdUseCase = new GetVehicleHoldUseCase(store, clock);
        listUseCase = new ListReservationsUseCase(store, clock);
    }

    @Nested
    class CreateReservationTests {

        @Test
        void createsActiveReservationAndDispatchesVehicleReserved() {
            UUID idemKey = UUID.randomUUID();
            UUID corrId = UUID.randomUUID();

            var result = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(CALLER_A, VEH_1, idemKey, corrId)));

            assertEquals(VEH_1, result.reservation().vehicleId());
            assertEquals(USER_A, result.reservation().userId());
            assertEquals(T0.plus(Duration.ofMinutes(15)), result.reservation().expiresAt());
            assertEquals(corrId, result.reservation().originCorrelationId());
            assertEquals(1, dispatcher.dispatched().size());
            EventDispatcher.OutgoingEvent out = dispatcher.dispatched().get(0);
            assertEquals(corrId, out.correlationId());
            assertInstanceOf(DomainEvent.VehicleReserved.class, out.event());
        }

        @Test
        void rejectsServiceTokenOrNonUserRole() {
            assertInstanceOf(
                    CreateReservation.Result.Forbidden.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_SVC_USER, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
            assertInstanceOf(
                    CreateReservation.Result.Forbidden.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_ADMIN, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
        }

        @Test
        void replaysExistingReservationWithoutCallingAvailabilityEvenIfAlreadyConverted() {
            UUID idemKey = UUID.randomUUID();
            var created = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(CALLER_A, VEH_1, idemKey, UUID.randomUUID())));

            // Convertir la reserva y tirar availability
            store.seedReservation(
                    new ConvertedReservation(
                            new ReservationDetails(
                                    created.reservation().reservationId(), VEH_1, VehicleType.SCOOTER, USER_A, ZONE,
                                    new ReservationWindow(T0, T0.plus(Duration.ofMinutes(15))), created.reservation().originCorrelationId()),
                            2L, T0.plusSeconds(60), new RideId("ride-1")),
                    false);
            availability.down(true);
            availability.resetCalls();

            var replayed = assertInstanceOf(
                    CreateReservation.Result.Replayed.class,
                    createUseCase.execute(new CreateReservation.Command(CALLER_A, VEH_1, idemKey, UUID.randomUUID())));

            assertInstanceOf(ConvertedReservation.class, replayed.reservation());
            assertEquals(0, availability.calls());
        }

        @Test
        void rejectsIdempotencyKeyReusedByAnotherUserOrVehicle() {
            UUID idemKey = UUID.randomUUID();
            createUseCase.execute(new CreateReservation.Command(CALLER_A, VEH_1, idemKey, UUID.randomUUID()));

            assertInstanceOf(
                    CreateReservation.Result.IdempotencyKeyReused.class,
                    createUseCase.execute(new CreateReservation.Command(CALLER_A, VEH_2, idemKey, UUID.randomUUID())));
            assertInstanceOf(
                    CreateReservation.Result.IdempotencyKeyReused.class,
                    createUseCase.execute(new CreateReservation.Command(CALLER_B, VEH_1, idemKey, UUID.randomUUID())));
        }

        @Test
        void mapsAvailabilityNotFoundNotAvailableAndUnavailable() {
            availability.remove(VEH_1);
            assertInstanceOf(
                    CreateReservation.Result.VehicleNotFound.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));

            availability.putState(VEH_1, VehicleState.LOW_BATTERY);
            var notAvailable = assertInstanceOf(
                    CreateReservation.Result.VehicleNotAvailable.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
            assertEquals(Optional.of(VehicleState.LOW_BATTERY), notAvailable.currentState());

            availability.down(true);
            assertInstanceOf(
                    CreateReservation.Result.DependencyUnavailable.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
        }

        @Test
        void blocksWhenActiveRideMarkerValidAndAllowsWhenMarkerTtlExpiredN5() {
            store.seedActiveRide(new ReservationReader.ActiveRideMarker(
                    VEH_1, new RideId("ride-1"), USER_B, T0, T0.plus(Duration.ofHours(24))));

            var blocked = assertInstanceOf(
                    CreateReservation.Result.VehicleNotAvailable.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
            assertEquals(Optional.of(VehicleState.IN_USE), blocked.currentState());

            // N5: 24h + 1s después el TTL defensivo ya venció -> ya no bloquea
            clock.advance(Duration.ofHours(24).plusSeconds(1));
            var created = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
            assertEquals(VEH_1, created.reservation().vehicleId());
        }

        @Test
        void inlinePreExpiresExpiredVehicleAndUserHoldsPublishingReservationExpiredWithOriginCorrelationId() {
            UUID oldCorrA = UUID.randomUUID();
            UUID oldCorrB = UUID.randomUUID();
            ActiveReservation oldVehRes = new ActiveReservation(
                    new ReservationDetails(
                            new ReservationId("res-old-veh"), VEH_1, VehicleType.SCOOTER, USER_B, ZONE,
                            new ReservationWindow(T0, T0.plus(Duration.ofMinutes(15))), oldCorrB),
                    1L);
            ActiveReservation oldUsrRes = new ActiveReservation(
                    new ReservationDetails(
                            new ReservationId("res-old-usr"), VEH_2, VehicleType.BIKE, USER_A, ZONE,
                            new ReservationWindow(T0, T0.plus(Duration.ofMinutes(15))), oldCorrA),
                    1L);
            store.seedReservation(oldVehRes, true);
            store.seedReservation(oldUsrRes, true);

            // Exactamente en expiresAt == now
            clock.set(T0.plus(Duration.ofMinutes(15)));
            UUID newCorr = UUID.randomUUID();
            var created = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), newCorr)));

            assertEquals(VEH_1, created.reservation().vehicleId());
            // Deben haberse despachado 2 ReservationExpired (con sus originCorrelationId) + 1 VehicleReserved
            assertEquals(3, dispatcher.dispatched().size());
            assertInstanceOf(DomainEvent.ReservationExpired.class, dispatcher.dispatched().get(0).event());
            assertEquals(oldCorrB, dispatcher.dispatched().get(0).correlationId());
            assertInstanceOf(DomainEvent.ReservationExpired.class, dispatcher.dispatched().get(1).event());
            assertEquals(oldCorrA, dispatcher.dispatched().get(1).correlationId());
            assertInstanceOf(DomainEvent.VehicleReserved.class, dispatcher.dispatched().get(2).event());
            assertEquals(newCorr, dispatcher.dispatched().get(2).correlationId());
        }

        @Test
        void boundedSingleRetrySucceedsWhenVehicleHoldVanishesBetweenConflictAndReReadB3() {
            // Inyecta un hold temporal que falla el primer intento y desaparece antes de releer
            store.beforeNextCreate(() -> store.seedVehicleHold(new ActiveHold(
                    VEH_1, new ReservationId("res-transient"), USER_B, T0.plusSeconds(30))));
            // Usamos un store que suelta el hold justo tras el primer conflicto: simulamos con hold vencido en retry
            UUID oldCorr = UUID.randomUUID();
            ActiveReservation expiringNow = new ActiveReservation(
                    new ReservationDetails(
                            new ReservationId("res-just-expired"), VEH_1, VehicleType.SCOOTER, USER_B, ZONE,
                            new ReservationWindow(T0.minus(Duration.ofMinutes(15)), T0), oldCorr),
                    1L);
            store.beforeNextCreate(() -> store.seedReservation(expiringNow, true));

            var created = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));

            assertEquals(VEH_1, created.reservation().vehicleId());
            assertEquals(2, dispatcher.dispatched().size());
            assertInstanceOf(DomainEvent.ReservationExpired.class, dispatcher.dispatched().get(0).event());
            assertInstanceOf(DomainEvent.VehicleReserved.class, dispatcher.dispatched().get(1).event());
        }

        @Test
        void returnsActiveReservationExistsWithExistingReservationId() {
            var first = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));

            var conflict = assertInstanceOf(
                    CreateReservation.Result.ActiveReservationExists.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_2, UUID.randomUUID(), UUID.randomUUID())));
            assertEquals(Optional.of(first.reservation().reservationId()), conflict.existingReservationId());
        }

        @Test
        void exhaustedRetriesWithExpiredVehicleOrUserHoldExpireInlineAndReturnConcurrentConflict() {
            // Escenario 1: primer intento encuentra vehicle hold vencido (se expira y reintenta);
            // en el segundo intento vuelve a aparecer otro vehicle hold ya vencido -> expira en línea y devuelve ConcurrentConflict (nunca RESERVED)
            ActiveReservation expiredVeh1 = new ActiveReservation(
                    new ReservationDetails(
                            new ReservationId("res-exp-veh-1"), VEH_1, VehicleType.SCOOTER, USER_B, ZONE,
                            new ReservationWindow(T0.minus(Duration.ofMinutes(20)), T0.minus(Duration.ofMinutes(5))), UUID.randomUUID()),
                    1L);
            ActiveReservation expiredVeh2 = new ActiveReservation(
                    new ReservationDetails(
                            new ReservationId("res-exp-veh-2"), VEH_1, VehicleType.SCOOTER, USER_B, ZONE,
                            new ReservationWindow(T0.minus(Duration.ofMinutes(18)), T0.minus(Duration.ofMinutes(3))), UUID.randomUUID()),
                    1L);

            store.beforeNextCreate(() -> {
                store.seedReservation(expiredVeh1, true);
                store.beforeNextCreate(() -> store.seedReservation(expiredVeh2, true));
            });

            var vehOutcome = createUseCase.execute(new CreateReservation.Command(
                    CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID()));
            assertInstanceOf(CreateReservation.Result.ConcurrentConflict.class, vehOutcome);
            assertInstanceOf(
                    ExpiredReservation.class,
                    assertInstanceOf(Lookup.Found.class, store.findById(expiredVeh2.reservationId())).value());

            // Escenario 2: mismo caso sobre USER#HOLD -> expira en línea y devuelve ConcurrentConflict (nunca el id de una reserva vencida)
            ActiveReservation expiredUsr1 = new ActiveReservation(
                    new ReservationDetails(
                            new ReservationId("res-exp-usr-1"), VEH_2, VehicleType.BIKE, USER_A, ZONE,
                            new ReservationWindow(T0.minus(Duration.ofMinutes(20)), T0.minus(Duration.ofMinutes(5))), UUID.randomUUID()),
                    1L);
            ActiveReservation expiredUsr2 = new ActiveReservation(
                    new ReservationDetails(
                            new ReservationId("res-exp-usr-2"), VEH_2, VehicleType.BIKE, USER_A, ZONE,
                            new ReservationWindow(T0.minus(Duration.ofMinutes(18)), T0.minus(Duration.ofMinutes(3))), UUID.randomUUID()),
                    1L);

            store.beforeNextCreate(() -> {
                store.seedReservation(expiredUsr1, true);
                store.beforeNextCreate(() -> store.seedReservation(expiredUsr2, true));
            });

            var usrOutcome = createUseCase.execute(new CreateReservation.Command(
                    CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID()));
            assertInstanceOf(CreateReservation.Result.ConcurrentConflict.class, usrOutcome);
            assertInstanceOf(
                    ExpiredReservation.class,
                    assertInstanceOf(Lookup.Found.class, store.findById(expiredUsr2.reservationId())).value());
        }

        @Test
        void returnsConcurrentConflictOnCreateAndCancelAndTruncatesPersistedInstantsToMillisM5() {
            // 1. ConcurrentConflict en create -> 409 concurrent-update
            store.failNextCreateWithConcurrentConflict();
            assertInstanceOf(
                    CreateReservation.Result.ConcurrentConflict.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));

            // 2. Crea con nanosegundos -> almacenado recortado a .SSS (paridad con DynamoDB)
            clock.set(Instant.parse("2026-11-15T09:00:00.123456789Z"));
            var created = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
            Reservation persisted = assertInstanceOf(
                    Reservation.class,
                    assertInstanceOf(Lookup.Found.class, store.findById(created.reservation().reservationId())).value());
            assertEquals(Instant.parse("2026-11-15T09:00:00.123Z"), persisted.reservedAt());

            // 3. ConcurrentConflict en cancel -> 409 concurrent-update
            store.failNextCancelWithConcurrentConflict();
            assertInstanceOf(
                    CancelReservation.Result.ConcurrentConflict.class,
                    cancelUseCase.execute(new CancelReservation.Command(
                            CALLER_A,
                            created.reservation().reservationId(),
                            Optional.empty(),
                            UUID.randomUUID(),
                            UUID.randomUUID())));
        }

        @Test
        void rereadsIdempotencyAndHoldsAfterConcurrentConflictOnCreateN1() {
            // Carrera 4: la petición gemela gana y escribe IDEMPOTENCY# mientras esta agota reintentos -> 200 Replayed
            UUID sharedKey = UUID.randomUUID();
            ActiveReservation winnerSameKey = new ActiveReservation(
                    new ReservationDetails(
                            new ReservationId("res-race4-winner"), VEH_1, VehicleType.SCOOTER, USER_A, ZONE,
                            new ReservationWindow(T0, T0.plus(Duration.ofMinutes(15))), UUID.randomUUID()),
                    1L);
            store.beforeNextCreate(() -> {
                store.create(
                        winnerSameKey,
                        sharedKey,
                        new IdempotencyStore.IdempotencyRecord(
                                CreateReservationUseCase.OPERATION, USER_A.value() + ":" + VEH_1.value(), winnerSameKey.reservationId()),
                        List.of(),
                        T0);
                store.failNextCreateWithConcurrentConflict();
            });
            var replayed = assertInstanceOf(
                    CreateReservation.Result.Replayed.class,
                    createUseCase.execute(new CreateReservation.Command(CALLER_A, VEH_1, sharedKey, UUID.randomUUID())));
            assertEquals(winnerSameKey.reservationId(), replayed.reservation().reservationId());

            // Carrera 1: usuario B pierde frente a usuario A en VEH_1 con ConcurrentConflict -> 409 vehicle-not-available (RESERVED)
            store.failNextCreateWithConcurrentConflict();
            var race1 = assertInstanceOf(
                    CreateReservation.Result.VehicleNotAvailable.class,
                    createUseCase.execute(new CreateReservation.Command(CALLER_B, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
            assertEquals(Optional.of(VehicleState.RESERVED), race1.currentState());

            // USER#HOLD ganado concurrentemente en otro vehículo -> 409 active-reservation-exists
            store.failNextCreateWithConcurrentConflict();
            var userConflict = assertInstanceOf(
                    CreateReservation.Result.ActiveReservationExists.class,
                    createUseCase.execute(new CreateReservation.Command(CALLER_A, VEH_2, UUID.randomUUID(), UUID.randomUUID())));
            assertEquals(Optional.of(winnerSameKey.reservationId()), userConflict.existingReservationId());

            // VEHICLE#RIDE activo escrito concurrentemente -> 409 vehicle-not-available (IN_USE)
            VehicleId veh3 = new VehicleId("veh-0003");
            availability.putAvailable(veh3, VehicleType.SCOOTER, ZONE);
            store.beforeNextCreate(() -> {
                store.seedActiveRide(new ReservationReader.ActiveRideMarker(
                        veh3, new RideId("ride-in-progress"), USER_B, T0, T0.plus(Duration.ofHours(24))));
                store.failNextCreateWithConcurrentConflict();
            });
            var inUse = assertInstanceOf(
                    CreateReservation.Result.VehicleNotAvailable.class,
                    createUseCase.execute(new CreateReservation.Command(CALLER_B, veh3, UUID.randomUUID(), UUID.randomUUID())));
            assertEquals(Optional.of(VehicleState.IN_USE), inUse.currentState());
        }
    }

    @Nested
    class CancelReservationTests {

        @Test
        void cancelsActiveReservationAndDispatchesReservationCancelled() {
            var created = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
            dispatcher.clear();

            clock.advance(Duration.ofMinutes(3));
            UUID cancelKey = UUID.randomUUID();
            UUID cancelCorr = UUID.randomUUID();
            var cancelled = assertInstanceOf(
                    CancelReservation.Result.Cancelled.class,
                    cancelUseCase.execute(new CancelReservation.Command(
                            CALLER_A,
                            created.reservation().reservationId(),
                            Optional.of(new CancellationReason("Changed plans")),
                            cancelKey,
                            cancelCorr)));

            assertEquals(2L, cancelled.reservation().version());
            assertEquals(Optional.of(new CancellationReason("Changed plans")), cancelled.reservation().cancellationReason());
            assertEquals(1, dispatcher.dispatched().size());
            assertEquals(cancelCorr, dispatcher.dispatched().get(0).correlationId());
            assertInstanceOf(DomainEvent.ReservationCancelled.class, dispatcher.dispatched().get(0).event());

            // Repetición idempotente devuelve Replayed sin publicar de nuevo
            var replayed = assertInstanceOf(
                    CancelReservation.Result.Replayed.class,
                    cancelUseCase.execute(new CancelReservation.Command(
                            CALLER_A,
                            created.reservation().reservationId(),
                            Optional.of(new CancellationReason("Changed plans")),
                            cancelKey,
                            UUID.randomUUID())));
            assertInstanceOf(CancelledReservation.class, replayed.reservation());
            assertEquals(1, dispatcher.dispatched().size());
        }

        @Test
        void checksOwnershipBeforeStateAndRejectsNonOwnerWithForbidden() {
            var created = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
            clock.advance(Duration.ofMinutes(20)); // incluso vencida, otro usuario recibe 403 antes que 409

            assertInstanceOf(
                    CancelReservation.Result.Forbidden.class,
                    cancelUseCase.execute(new CancelReservation.Command(
                            CALLER_B,
                            created.reservation().reservationId(),
                            Optional.empty(),
                            UUID.randomUUID(),
                            UUID.randomUUID())));
        }

        @Test
        void expiresInlineWhenAlreadyExpiredAtCancelTimeAndReturnsInvalidStateExpired() {
            UUID originCorr = UUID.randomUUID();
            var created = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), originCorr)));
            dispatcher.clear();

            clock.set(T0.plus(Duration.ofMinutes(15))); // expiresAt == now
            var rejected = assertInstanceOf(
                    CancelReservation.Result.InvalidState.class,
                    cancelUseCase.execute(new CancelReservation.Command(
                            CALLER_A,
                            created.reservation().reservationId(),
                            Optional.empty(),
                            UUID.randomUUID(),
                            UUID.randomUUID())));

            ExpiredReservation expired = assertInstanceOf(ExpiredReservation.class, rejected.current());
            assertEquals(T0.plus(Duration.ofMinutes(15)), expired.expiredAt());
            assertEquals(Reservation.Action.CANCEL, rejected.action());
            assertEquals(1, dispatcher.dispatched().size());
            assertEquals(originCorr, dispatcher.dispatched().get(0).correlationId());
            assertInstanceOf(DomainEvent.ReservationExpired.class, dispatcher.dispatched().get(0).event());
        }

        @Test
        void reReadsConsistentStateOnTxCancelConflictM5() {
            var created = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
            dispatcher.clear();

            // Justo antes de TX-CANCEL la reserva pasa a CONVERTED por RideStarted concurrente
            store.beforeNextCancel(() -> store.seedReservation(
                    new ConvertedReservation(
                            new ReservationDetails(
                                    created.reservation().reservationId(), VEH_1, VehicleType.SCOOTER, USER_A, ZONE,
                                    new ReservationWindow(T0, T0.plus(Duration.ofMinutes(15))), created.reservation().originCorrelationId()),
                            2L, T0.plusSeconds(30), new RideId("ride-99")),
                    false));

            var rejected = assertInstanceOf(
                    CancelReservation.Result.InvalidState.class,
                    cancelUseCase.execute(new CancelReservation.Command(
                            CALLER_A,
                            created.reservation().reservationId(),
                            Optional.empty(),
                            UUID.randomUUID(),
                            UUID.randomUUID())));
            assertInstanceOf(ConvertedReservation.class, rejected.current());
            assertEquals(Reservation.Action.CANCEL, rejected.action());
        }

        @Test
        void selfRepairsWhenHoldItemIsMissingP1() {
            var created = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
            store.removeVehicleHold(VEH_1);

            var cancelled = assertInstanceOf(
                    CancelReservation.Result.Cancelled.class,
                    cancelUseCase.execute(new CancelReservation.Command(
                            CALLER_A,
                            created.reservation().reservationId(),
                            Optional.empty(),
                            UUID.randomUUID(),
                            UUID.randomUUID())));
            assertEquals(2L, cancelled.reservation().version());
        }
    }

    @Nested
    class QueryUseCasesTests {

        @Test
        void getReservationAppliesOwnershipAndLazyProjectionWithoutMutatingStore() {
            var created = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
            ReservationId id = created.reservation().reservationId();

            assertInstanceOf(
                    GetReservation.Result.Forbidden.class,
                    getUseCase.execute(new GetReservation.Command(CALLER_B, id)));
            assertInstanceOf(
                    GetReservation.Result.Found.class,
                    getUseCase.execute(new GetReservation.Command(CALLER_MAINT, id)));

            clock.set(T0.plus(Duration.ofMinutes(15)));
            var found = assertInstanceOf(
                    GetReservation.Result.Found.class,
                    getUseCase.execute(new GetReservation.Command(CALLER_A, id)));
            ExpiredReservation projected = assertInstanceOf(ExpiredReservation.class, found.reservation());
            assertEquals(T0.plus(Duration.ofMinutes(15)), projected.expiredAt());
            assertEquals(1L, projected.version());

            // En el store sigue sin mutar (ACTIVE v1)
            var stored = assertInstanceOf(Lookup.Found.class, store.findById(id));
            assertInstanceOf(ActiveReservation.class, stored.value());
        }

        @Test
        void getVehicleHoldProtectsOtherUsersReservationIdAndProjectsExpiredAsEmpty() {
            var created = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
            ReservationId id = created.reservation().reservationId();

            var ownerView = assertInstanceOf(
                    GetVehicleHold.Result.Found.class,
                    holdUseCase.execute(new GetVehicleHold.Command(CALLER_A, VEH_1))).view();
            assertTrue(ownerView.held());
            assertTrue(ownerView.heldByRequester());
            assertEquals(Optional.of(id), ownerView.reservationId());

            var otherUserView = assertInstanceOf(
                    GetVehicleHold.Result.Found.class,
                    holdUseCase.execute(new GetVehicleHold.Command(CALLER_B, VEH_1))).view();
            assertTrue(otherUserView.held());
            assertFalse(otherUserView.heldByRequester());
            assertEquals(Optional.empty(), otherUserView.reservationId());

            var maintView = assertInstanceOf(
                    GetVehicleHold.Result.Found.class,
                    holdUseCase.execute(new GetVehicleHold.Command(CALLER_MAINT, VEH_1))).view();
            assertTrue(maintView.held());
            assertFalse(maintView.heldByRequester());
            assertEquals(Optional.of(id), maintView.reservationId());

            clock.set(T0.plus(Duration.ofMinutes(15)));
            var expiredView = assertInstanceOf(
                    GetVehicleHold.Result.Found.class,
                    holdUseCase.execute(new GetVehicleHold.Command(CALLER_A, VEH_1))).view();
            assertFalse(expiredView.held());
            assertFalse(expiredView.heldByRequester());
            assertEquals(Optional.empty(), expiredView.reservationId());
            assertEquals(Optional.empty(), expiredView.expiresAt());
        }

        @Test
        void listReservationsEnforcesUserOwnershipAndLazyProjectsStatuses() {
            createUseCase.execute(new CreateReservation.Command(
                    CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID()));

            // Un usuario no puede consultar reservas de otro usuario
            assertInstanceOf(
                    ListReservations.Result.Forbidden.class,
                    listUseCase.execute(new ListReservations.Command(
                            CALLER_B,
                            new ReservationFilter(Set.of(), Optional.of(USER_A), Optional.empty(), Optional.empty()),
                            new PageRequest(50, Optional.empty()))));

            // Al vencer: filtrando por ACTIVE se omite, filtrando por EXPIRED se incluye
            clock.set(T0.plus(Duration.ofMinutes(15)));
            var activePage = assertInstanceOf(
                    ListReservations.Result.Listed.class,
                    listUseCase.execute(new ListReservations.Command(
                            CALLER_A,
                            new ReservationFilter(Set.of(ReservationFilter.State.ACTIVE), Optional.empty(), Optional.empty(), Optional.empty()),
                            new PageRequest(50, Optional.empty())))).page();
            assertTrue(activePage.items().isEmpty());

            var expiredPage = assertInstanceOf(
                    ListReservations.Result.Listed.class,
                    listUseCase.execute(new ListReservations.Command(
                            CALLER_A,
                            new ReservationFilter(Set.of(ReservationFilter.State.EXPIRED), Optional.empty(), Optional.empty(), Optional.empty()),
                            new PageRequest(50, Optional.empty())))).page();
            assertEquals(1, expiredPage.items().size());
            assertInstanceOf(ExpiredReservation.class, expiredPage.items().get(0));
        }

        @Test
        void rejectsServiceAdminTokenOnReadEndpointsWhileAllowingHumanAdmin() {
            var created = assertInstanceOf(
                    CreateReservation.Result.Created.class,
                    createUseCase.execute(new CreateReservation.Command(
                            CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID())));
            ReservationId resId = created.reservation().reservationId();
            Caller serviceAdmin = new Caller.Service(
                    new ServiceId("svc-reservation-expiration"), RoleSet.of(Role.ADMIN));

            // Token de servicio (incluso con rol ADMIN) -> Forbidden en consultas
            assertInstanceOf(
                    GetReservation.Result.Forbidden.class,
                    getUseCase.execute(new GetReservation.Command(serviceAdmin, resId)));
            assertInstanceOf(
                    ListReservations.Result.Forbidden.class,
                    listUseCase.execute(new ListReservations.Command(
                            serviceAdmin,
                            new ReservationFilter(Set.of(), Optional.empty(), Optional.empty(), Optional.empty()),
                            new PageRequest(50, Optional.empty()))));
            assertInstanceOf(
                    GetVehicleHold.Result.Forbidden.class,
                    holdUseCase.execute(new GetVehicleHold.Command(serviceAdmin, VEH_1)));

            // Admin humano -> permitido en todos los endpoints de lectura
            assertInstanceOf(
                    GetReservation.Result.Found.class,
                    getUseCase.execute(new GetReservation.Command(CALLER_ADMIN, resId)));
            assertInstanceOf(
                    ListReservations.Result.Listed.class,
                    listUseCase.execute(new ListReservations.Command(
                            CALLER_ADMIN,
                            new ReservationFilter(Set.of(), Optional.empty(), Optional.empty(), Optional.empty()),
                            new PageRequest(50, Optional.empty()))));
            var adminHold = assertInstanceOf(
                    GetVehicleHold.Result.Found.class,
                    holdUseCase.execute(new GetVehicleHold.Command(CALLER_ADMIN, VEH_1))).view();
            assertEquals(Optional.of(resId), adminHold.reservationId());
        }
    }

    /** La huella guardada no puede cambiar de formato: las claves ya persistidas deben seguir reconociéndose. */
    @Nested
    class StoredFingerprintTests {

        @Test
        void createStoresUserAndVehicleSeparatedByColon() {
            UUID key = UUID.randomUUID();
            createUseCase.execute(new CreateReservation.Command(CALLER_A, VEH_1, key, UUID.randomUUID()));

            assertEquals(
                    new Lookup.Found<>(new IdempotencyStore.IdempotencyRecord(
                            "CREATE_RESERVATION",
                            USER_A.value() + ":veh-0001",
                            new ReservationId("res-1"))),
                    store.find(key));
        }

        @Test
        void cancelStoresUserReservationAndReasonSeparatedByColon() {
            assertEquals(USER_A.value() + ":res-1:Cambio: otro plan", fingerprintOfCancel(Optional.of("Cambio: otro plan")));
        }

        @Test
        void cancelWithoutReasonKeepsTheTrailingColon() {
            assertEquals(USER_A.value() + ":res-1:", fingerprintOfCancel(Optional.empty()));
        }

        private String fingerprintOfCancel(Optional<String> reason) {
            createUseCase.execute(new CreateReservation.Command(CALLER_A, VEH_1, UUID.randomUUID(), UUID.randomUUID()));
            UUID key = UUID.randomUUID();
            cancelUseCase.execute(new CancelReservation.Command(
                    CALLER_A, new ReservationId("res-1"), reason.map(CancellationReason::new), key, UUID.randomUUID()));
            var found = assertInstanceOf(Lookup.Found.class, store.find(key));
            var stored = assertInstanceOf(IdempotencyStore.IdempotencyRecord.class, found.value());
            assertEquals("CANCEL_RESERVATION", stored.operation());
            return stored.fingerprint();
        }
    }
}
