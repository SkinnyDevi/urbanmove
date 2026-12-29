package com.urbanmove.incidents.contract;

import static com.urbanmove.incidents.contract.ServiceContract.AVAILABILITY;

import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;

/** Respuestas de `availability` que cumplen su contrato. */
public interface AvailabilityReplies {

    String VEHICLE = "/availability/vehicles/{vehicleId}";

    static StubReply vehicle(String status) {
        return AVAILABILITY.reply("GET", VEHICLE, 200, """
                {"vehicleId": "veh-0042", "vehicleType": "SCOOTER", "zoneId": "tafira", "status": "%s",
                 "reservable": false, "updatedAt": "2026-11-15T10:29:00Z"}
                """.formatted(status));
    }
}
