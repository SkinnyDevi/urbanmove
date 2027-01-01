package com.urbanmove.rides.architecture.model.ride.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.rides.architecture.model.ParseResult;
import com.urbanmove.rides.architecture.model.TransitionResult;
import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.ride.pricing.Money;
import com.urbanmove.rides.architecture.model.ride.pricing.PerMinutePricingStrategy;
import com.urbanmove.rides.architecture.model.ride.pricing.PerMinuteTariff;
import com.urbanmove.rides.architecture.model.ride.pricing.RidePricingStrategy;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Pruebas del agregado `Ride` (matriz completa de estados), `RidePricingStrategy` (D6) y value objects. */
final class RideStateMachineTest {

    private static final Instant T0 = Instant.parse("2026-11-15T09:05:00.000Z");
    private static final RidePricingStrategy PRICING = PerMinutePricingStrategy.standard();

    @Test
    void startProducesActiveRideAndRideStartedEvent() {
        RideChange<ActiveRide> started = ActiveRide.start(new RideDetails(
                new RideId("ride-0456"),
                new VehicleId("veh-0042"),
                VehicleType.SCOOTER,
                new UserId("usr-0007"),
                Optional.of(new ReservationId("res-0123")),
                new ZoneId("tafira"),
                T0));

        assertEquals(1L, started.ride().version());
        assertEquals(Optional.of(new ReservationId("res-0123")), started.ride().reservationId());
        assertEquals(1, started.events().size());
        DomainEvent.RideStarted event =
                assertInstanceOf(DomainEvent.RideStarted.class, started.events().getFirst());
        assertEquals(new RideId("ride-0456"), event.details().rideId());
        assertEquals(Optional.of(new ReservationId("res-0123")), event.details().reservationId());
        assertEquals(T0, event.details().startedAt());
    }

    @Test
    void activeToFinishedTransitionComputesDurationCostAndEmitsRideFinished() {
        ActiveRide active = ActiveRide.start(new RideDetails(
                new RideId("ride-0456"),
                new VehicleId("veh-0042"),
                VehicleType.SCOOTER,
                new UserId("usr-0007"),
                Optional.of(new ReservationId("res-0123")),
                new ZoneId("tafira"),
                T0)).ride();

        // Ejemplo contrato rides.yaml: SCOOTER 1350 s = 23 min -> 1.00 + 23 * 0.17 = 4.91 EUR
        Instant finishedAt = T0.plusSeconds(1350);
        TransitionResult<RideChange<FinishedRide>, Ride.Action> result = active.finish(
                new ZoneId("mesa-y-lopez"),
                Optional.of(new DistanceKm(new BigDecimal("6.4"))),
                finishedAt,
                PRICING);

        var transitioned = assertInstanceOf(TransitionResult.Transitioned.class, result);
        @SuppressWarnings("unchecked")
        RideChange<FinishedRide> payload = (RideChange<FinishedRide>) transitioned.value();
        FinishedRide finished = payload.ride();

        assertEquals(2L, finished.version());
        assertEquals(1350L, finished.durationSeconds());
        assertEquals(new Money(new BigDecimal("4.91"), "EUR"), finished.preliminaryCost());
        assertEquals(Optional.of(new DistanceKm(new BigDecimal("6.4"))), finished.distanceKm());

        DomainEvent.RideFinished event =
                assertInstanceOf(DomainEvent.RideFinished.class, payload.events().getFirst());
        assertEquals(new ZoneId("mesa-y-lopez"), event.completion().destinationZoneId());
        assertEquals(new BigDecimal("4.91"), event.completion().preliminaryCost().amount());
        assertEquals("EUR", event.completion().preliminaryCost().currency());
    }

    @Test
    void finishedIsTerminalAndRejectsFinish() {
        ActiveRide active = ActiveRide.start(new RideDetails(
                new RideId("ride-0457"),
                new VehicleId("veh-0018"),
                VehicleType.BIKE,
                new UserId("usr-0007"),
                Optional.empty(),
                new ZoneId("las-canteras"),
                T0)).ride();

        var transitioned = assertInstanceOf(
                TransitionResult.Transitioned.class,
                active.finish(
                        new ZoneId("tafira"),
                        Optional.empty(),
                        T0.plusSeconds(740),
                        PRICING));
        @SuppressWarnings("unchecked")
        FinishedRide finished = ((RideChange<FinishedRide>) transitioned.value()).ride();

        // Ejemplo contrato rides.yaml: BIKE 740 s = 13 min -> 0.50 + 13 * 0.10 = 1.80 EUR
        assertEquals(new Money(new BigDecimal("1.80"), "EUR"), finished.preliminaryCost());

        var rejected = assertInstanceOf(
                TransitionResult.Rejected.class,
                finished.finish(
                        new ZoneId("triana"),
                        Optional.empty(),
                        T0.plusSeconds(900),
                        PRICING));
        assertEquals(Ride.Action.FINISH, rejected.action());
    }

    @Test
    void finishClampsNegativeClockSkewToZeroDuration() {
        ActiveRide active = ActiveRide.start(new RideDetails(
                new RideId("ride-skew"),
                new VehicleId("veh-0018"),
                VehicleType.BIKE,
                new UserId("usr-0007"),
                Optional.empty(),
                new ZoneId("las-canteras"),
                T0)).ride();

        var transitioned = assertInstanceOf(
                TransitionResult.Transitioned.class,
                active.finish(
                        new ZoneId("las-canteras"),
                        Optional.empty(),
                        T0.minusSeconds(5),
                        PRICING));
        @SuppressWarnings("unchecked")
        FinishedRide finished = ((RideChange<FinishedRide>) transitioned.value()).ride();
        assertEquals(0L, finished.durationSeconds());
        assertEquals(T0, finished.finishedAt());
        assertEquals(new Money(new BigDecimal("0.50"), "EUR"), finished.preliminaryCost());
    }

    @Test
    void pricingStrategyMatchesRulesJavaAndContractExamples() {
        assertEquals(new BigDecimal("0.50"), cost(VehicleType.BIKE, 0).amount());
        assertEquals(new BigDecimal("0.60"), cost(VehicleType.BIKE, 1).amount());
        assertEquals(new BigDecimal("0.60"), cost(VehicleType.BIKE, 60).amount());
        assertEquals(new BigDecimal("0.70"), cost(VehicleType.BIKE, 61).amount());
        assertEquals(new BigDecimal("1.80"), cost(VehicleType.BIKE, 740).amount());

        assertEquals(new BigDecimal("1.00"), cost(VehicleType.SCOOTER, 0).amount());
        assertEquals(new BigDecimal("1.17"), cost(VehicleType.SCOOTER, 1).amount());
        assertEquals(new BigDecimal("1.17"), cost(VehicleType.SCOOTER, 60).amount());
        assertEquals(new BigDecimal("1.34"), cost(VehicleType.SCOOTER, 61).amount());
        assertEquals(new BigDecimal("4.91"), cost(VehicleType.SCOOTER, 1350).amount());

        assertEquals("EUR", cost(VehicleType.SCOOTER, 1350).currency());
        assertThrows(IllegalArgumentException.class, () -> cost(VehicleType.BIKE, -1));
    }

    @Test
    void perMinuteTariffRejectsNegativeAmounts() {
        assertThrows(IllegalArgumentException.class,
                () -> new PerMinuteTariff(new BigDecimal("-0.01"), BigDecimal.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> new PerMinuteTariff(BigDecimal.ZERO, new BigDecimal("-0.01")));
    }

    @Test
    void finishBillsExactlyTheStoredWholeSeconds() {
        FinishedRide finished = finishAfter(VehicleType.BIKE, Duration.ofMillis(60_500), PRICING);

        assertEquals(60L, finished.durationSeconds());
        assertEquals(new Money(new BigDecimal("0.60"), "EUR"), finished.preliminaryCost());
    }

    @Test
    void finishPassesItsOwnVehicleTypeAndTruncatedDurationToTheStrategy() {
        List<Object> received = new ArrayList<>();
        RidePricingStrategy recording = (vehicleType, duration) -> {
            received.add(vehicleType);
            received.add(duration);
            return Money.eur(BigDecimal.ONE);
        };

        finishAfter(VehicleType.SCOOTER, Duration.ofMillis(60_500), recording);

        assertEquals(List.of(VehicleType.SCOOTER, Duration.ofSeconds(60)), received);
    }

    private static Money cost(VehicleType vehicleType, long seconds) {
        return PRICING.calculate(vehicleType, Duration.ofSeconds(seconds));
    }

    private static FinishedRide finishAfter(VehicleType vehicleType, Duration elapsed, RidePricingStrategy pricing) {
        ActiveRide active = ActiveRide.start(new RideDetails(
                new RideId("ride-0458"),
                new VehicleId("veh-0018"),
                vehicleType,
                new UserId("usr-0007"),
                Optional.empty(),
                new ZoneId("las-canteras"),
                T0)).ride();

        var transitioned = assertInstanceOf(
                TransitionResult.Transitioned.class,
                active.finish(new ZoneId("tafira"), Optional.empty(), T0.plus(elapsed), pricing));
        @SuppressWarnings("unchecked")
        RideChange<FinishedRide> change = (RideChange<FinishedRide>) transitioned.value();
        return change.ride();
    }

    @Test
    void valueObjectsValidateBounds() {
        assertTrue(DistanceKm.parse(new BigDecimal("0")).equals(
                new ParseResult.Valid<>(new DistanceKm(BigDecimal.ZERO))));
        assertInstanceOf(ParseResult.Invalid.class, DistanceKm.parse(new BigDecimal("-0.1")));
        assertThrows(IllegalArgumentException.class, () -> Money.eur(new BigDecimal("-1")));
        assertEquals(new BigDecimal("1.24"), Money.eur(new BigDecimal("1.235")).amount());
    }
}
