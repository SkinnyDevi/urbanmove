package com.urbanmove.rides.architecture.model.ride.lifecycle;

import com.urbanmove.rides.architecture.model.TransitionResult;
import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.ride.pricing.Money;
import com.urbanmove.rides.architecture.model.ride.pricing.RidePricingStrategy;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

/** Viaje en curso (`status = ACTIVE`). */
public record ActiveRide(RideDetails details, long version) implements Ride {

    public ActiveRide {
        if (version < 1L) {
            throw new IllegalArgumentException("version must be >= 1");
        }
    }

    public static RideChange<ActiveRide> start(RideDetails details) {
        DomainEvent event = new DomainEvent.RideStarted(details, details.startedAt());
        return new RideChange<>(new ActiveRide(details, 1L), List.of(event));
    }

    @Override
    public TransitionResult<RideChange<FinishedRide>, Action> finish(
            ZoneId destinationZoneId,
            Optional<DistanceKm> distanceKm,
            Instant finishedAt,
            RidePricingStrategy pricingStrategy) {
        RideCompletion completion = completionOf(destinationZoneId, distanceKm, finishedAt, pricingStrategy);
        FinishedRide finished = new FinishedRide(details, completion, version + 1L);
        DomainEvent event = new DomainEvent.RideFinished(details, completion, completion.finishedAt());
        return new TransitionResult.Transitioned<>(new RideChange<>(finished, List.of(event)));
    }

    private RideCompletion completionOf(
            ZoneId destinationZoneId,
            Optional<DistanceKm> distanceKm,
            Instant finishedAt,
            RidePricingStrategy pricingStrategy) {
        Instant startedAt = details.startedAt();
        Instant end = finishedAt.isBefore(startedAt) ? startedAt : finishedAt;
        Duration duration = Duration.between(startedAt, end).truncatedTo(ChronoUnit.SECONDS);
        Money cost = pricingStrategy.calculate(details.vehicleType(), duration);
        return new RideCompletion(destinationZoneId, end, duration.toSeconds(), distanceKm, cost);
    }
}
