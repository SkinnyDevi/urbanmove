package com.urbanmove.rides.infrastructure.out.persistence.item;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.urbanmove.rides.architecture.model.TransitionResult;
import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.ActiveRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.FinishedRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideChange;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideDetails;
import com.urbanmove.rides.architecture.model.ride.pricing.PerMinutePricingStrategy;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import com.urbanmove.rides.infrastructure.out.persistence.RidesTable;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Pruebas unitarias del mapeo entre el agregado `Ride` y su ítem DynamoDB (`RideItems`). */
final class RideItemsTest {

    private static final Instant T0 = Instant.parse("2026-11-15T09:05:00.000Z");

    @Test
    void activeProjectsToGsi1AndGsi2WhileFinishedRemovesGsi1() {
        ActiveRide active = ActiveRide.start(new RideDetails(
                new RideId("ride-0456"),
                new VehicleId("veh-0042"),
                VehicleType.SCOOTER,
                new UserId("usr-0007"),
                Optional.of(new ReservationId("res-0123")),
                new ZoneId("tafira"),
                T0)).ride();

        Map<String, AttributeValue> activeItem = RideItems.toItem(active);
        assertEquals("STATUS#ACTIVE", activeItem.get(RidesTable.GSI1_PK).s());
        assertEquals("USER#usr-0007", activeItem.get(RidesTable.GSI2_PK).s());
        assertEquals(active, RideItems.fromItem(activeItem));

        var transitioned = assertInstanceOf(
                TransitionResult.Transitioned.class,
                active.finish(
                        new ZoneId("mesa-y-lopez"),
                        Optional.of(new DistanceKm(new BigDecimal("6.4"))),
                        T0.plusSeconds(1350),
                        PerMinutePricingStrategy.standard()));
        @SuppressWarnings("unchecked")
        FinishedRide finished = ((RideChange<FinishedRide>) transitioned.value()).ride();

        Map<String, AttributeValue> finishedItem = RideItems.toItem(finished);
        assertFalse(finishedItem.containsKey(RidesTable.GSI1_PK));
        assertFalse(finishedItem.containsKey(RidesTable.GSI1_SK));
        assertEquals("USER#usr-0007", finishedItem.get(RidesTable.GSI2_PK).s());
        assertEquals("EUR", finishedItem.get("preliminaryCostCurrency").s());
        assertEquals(finished, RideItems.fromItem(finishedItem));
    }
}
