package com.urbanmove.incidents.infrastructure.out.availability;

import com.urbanmove.incidents.architecture.model.ParseResult;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleType;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog.VehicleLookup;
import com.urbanmove.incidents.infrastructure.http.HttpReply;
import com.urbanmove.incidents.infrastructure.http.JsonObject;
import java.util.Optional;

/** Respuesta de `availability` sobre un vehículo; su estado no importa para reportar una incidencia. */
record VehicleResponse(HttpReply reply) {

    private static final int OK = 200;
    private static final int NOT_FOUND = 404;

    VehicleLookup toLookup() {
        return switch (reply) {
            case HttpReply.Received(int status, String body) when status == OK -> JsonObject.parse(body)
                    .flatMap(VehicleResponse::vehicleIn)
                    .orElseGet(VehicleLookup.Unavailable::new);
            case HttpReply.Received(int status, String ignored) when status == NOT_FOUND ->
                    new VehicleLookup.NotFound();
            case HttpReply.Received ignored -> new VehicleLookup.Unavailable();
            case HttpReply.NoReply ignored -> new VehicleLookup.Unavailable();
        };
    }

    boolean isTransientFailure() {
        return switch (reply) {
            case HttpReply.NoReply ignored -> true;
            case HttpReply.Received received ->
                    received.isRequestTimeout() || received.isOverload() || received.isServerError();
        };
    }

    private static Optional<VehicleLookup> vehicleIn(JsonObject vehicle) {
        return vehicle.value("vehicleType", VehicleResponse::vehicleType)
                .flatMap(type -> vehicle.value("zoneId", ZoneId::parse)
                        .map(zoneId -> new VehicleLookup.Found(type, zoneId)));
    }

    private static ParseResult<VehicleType> vehicleType(String raw) {
        for (VehicleType type : VehicleType.values()) {
            if (type.name().equals(raw)) {
                return new ParseResult.Valid<>(type);
            }
        }
        return new ParseResult.Invalid<>("must be a known vehicle type");
    }
}
