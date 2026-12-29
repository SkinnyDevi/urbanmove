package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.IncidentSamples.VEHICLE;

import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog;
import java.util.concurrent.atomic.AtomicInteger;

/** `availability` de prueba: responde siempre lo mismo y cuenta las consultas. */
class FakeVehicleCatalog implements VehicleCatalog {

    private final AtomicInteger calls = new AtomicInteger();
    private volatile VehicleLookup reply = new VehicleLookup.Found(VEHICLE.type(), VEHICLE.zoneId());

    void replyWith(VehicleLookup newReply) {
        reply = newReply;
    }

    int calls() {
        return calls.get();
    }

    @Override
    public VehicleLookup find(VehicleId vehicleId) {
        calls.incrementAndGet();
        return reply;
    }
}
