package com.urbanmove.acquisitions.unit;

import static org.junit.jupiter.api.Assertions.*;

import com.urbanmove.acquisitions.application.CommandResult;
import com.urbanmove.acquisitions.application.IdempotencyKeyReusedException;
import com.urbanmove.acquisitions.application.RegisterAcquisitionCommand;
import com.urbanmove.acquisitions.application.RegisterAcquisitionUseCase;
import com.urbanmove.acquisitions.application.UnknownZoneException;
import com.urbanmove.acquisitions.application.ZonesUnavailableException;
import com.urbanmove.acquisitions.application.port.OutgoingEvent;
import com.urbanmove.acquisitions.domain.AcquisitionId;
import com.urbanmove.acquisitions.domain.Money;
import com.urbanmove.acquisitions.domain.Purchase;
import com.urbanmove.acquisitions.domain.VehicleId;
import com.urbanmove.acquisitions.domain.VehicleType;
import com.urbanmove.acquisitions.domain.ZoneId;
import com.urbanmove.acquisitions.domain.event.VehiclePurchased;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Caso de uso de registro: zona, vehicleIds, eventos, idempotencia y zones caído. */
class RegisterAcquisitionUseCaseTest {
    private static final String CORRELATION = "c9a8b7d6-0000-4000-8000-000000000001";

    private InMemoryAcquisitionStore store;
    private final List<OutgoingEvent> dispatched = new ArrayList<>();
    private final List<String> knownZones = new ArrayList<>(List.of("tafira", "triana"));
    private boolean zonesDown;
    private RegisterAcquisitionUseCase register;

    @BeforeEach
    void setUp() {
        store = new InMemoryAcquisitionStore();
        AtomicInteger next = new AtomicInteger();
        register = new RegisterAcquisitionUseCase(store, store, store, (zone, bearer, correlationId) -> {
            if (zonesDown) {
                throw new ZonesUnavailableException("down");
            }
            return knownZones.contains(zone.value());
        }, dispatched::addAll, () -> new AcquisitionId("acq-" + next.incrementAndGet()),
                () -> new VehicleId("veh-new-" + next.incrementAndGet()), UUID::randomUUID,
                Clock.fixed(Instant.parse("2026-11-28T10:00:00Z"), ZoneOffset.UTC));
    }

    private static RegisterAcquisitionCommand command(String key, int quantity, String zone, String price) {
        return new RegisterAcquisitionCommand(key, CORRELATION, "Bearer x", new Purchase(VehicleType.BIKE,
                "UrbanMove E-Bike City", quantity, LocalDate.parse("2026-11-20"),
                new Money(new BigDecimal(price), Money.EUR), new ZoneId(zone), null), "usr-admin-1");
    }

    @Test
    void aPurchaseGetsOneIdAndOneEventPerVehicle() {
        CommandResult result = register.execute(command(UUID.randomUUID().toString(), 3, "tafira", "1290"));

        assertFalse(result.replayed());
        assertEquals(3, result.acquisition().snapshot().vehicleIds().size());
        assertEquals(3, dispatched.size());
        assertEquals(3, store.outbox.size(), "los eventos se guardan en la bandeja de salida");
        assertEquals(result.acquisition().snapshot().vehicleIds(),
                dispatched.stream().map(e -> ((VehiclePurchased) e.event()).vehicleId()).toList());
        assertTrue(dispatched.stream().allMatch(e -> e.correlationId().equals(CORRELATION)));
    }

    @Test
    void repeatingTheRequestReturnsTheSamePurchaseWithoutNewVehicles() {
        String key = UUID.randomUUID().toString();
        CommandResult first = register.execute(command(key, 2, "tafira", "1290"));

        CommandResult again = register.execute(command(key, 2, "tafira", "1290.00"));

        assertTrue(again.replayed(), "1290 y 1290.00 son el mismo precio");
        assertEquals(first.acquisition().acquisitionId(), again.acquisition().acquisitionId());
        assertEquals(2, dispatched.size());
    }

    @Test
    void reusingTheKeyForADifferentPurchaseIsRejected() {
        String key = UUID.randomUUID().toString();
        register.execute(command(key, 2, "tafira", "1290"));

        assertThrows(IdempotencyKeyReusedException.class, () -> register.execute(command(key, 3, "tafira", "1290")));
    }

    @Test
    void anUnknownZoneIsRejectedAndNothingIsSaved() {
        assertThrows(UnknownZoneException.class,
                () -> register.execute(command(UUID.randomUUID().toString(), 2, "tafra", "1290")));
        assertTrue(store.acquisitions.isEmpty());
        assertTrue(dispatched.isEmpty());
    }

    @Test
    void withZonesDownThePurchaseCanBeRetriedLater() {
        String key = UUID.randomUUID().toString();
        zonesDown = true;
        assertThrows(ZonesUnavailableException.class, () -> register.execute(command(key, 1, "tafira", "1290")));

        zonesDown = false;
        assertFalse(register.execute(command(key, 1, "tafira", "1290")).replayed());
    }
}
