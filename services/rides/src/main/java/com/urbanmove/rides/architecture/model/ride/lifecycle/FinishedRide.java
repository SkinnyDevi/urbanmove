package com.urbanmove.rides.architecture.model.ride.lifecycle;

import com.urbanmove.rides.architecture.model.TransitionResult;
import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.ride.pricing.Money;
import com.urbanmove.rides.architecture.model.ride.pricing.RidePricingStrategy;
import java.time.Instant;
import java.util.Optional;

/** Viaje finalizado (`status = FINISHED`, estado terminal). */
public record FinishedRide(RideDetails details, RideCompletion completion, long version) implements Ride {

    public FinishedRide {
        if (version < 1L) {
            throw new IllegalArgumentException("version must be >= 1");
        }
        if (completion.finishedAt().isBefore(details.startedAt())) {
            throw new IllegalArgumentException("finishedAt must not be before startedAt");
        }
    }

    @Override
    public TransitionResult<RideChange<FinishedRide>, Action> finish(
            ZoneId destinationZoneId,
            Optional<DistanceKm> distanceKm,
            Instant finishedAt,
            RidePricingStrategy pricingStrategy) {
        return new TransitionResult.Rejected<>(Action.FINISH, "Ride is already FINISHED");
    }

    public ZoneId destinationZoneId() {
        return completion.destinationZoneId();
    }

    public Instant finishedAt() {
        return completion.finishedAt();
    }

    public long durationSeconds() {
        return completion.durationSeconds();
    }

    public Optional<DistanceKm> distanceKm() {
        return completion.distanceKm();
    }

    public Money preliminaryCost() {
        return completion.preliminaryCost();
    }
}
