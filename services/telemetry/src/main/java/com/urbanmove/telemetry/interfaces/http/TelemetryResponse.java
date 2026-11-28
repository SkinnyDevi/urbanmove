package com.urbanmove.telemetry.interfaces.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.urbanmove.telemetry.application.ReadingResult;
import com.urbanmove.telemetry.domain.Location;
import com.urbanmove.telemetry.domain.VehicleTelemetry;
import java.time.Instant;
import java.util.List;

/** DTO de salida: esquema VehicleTelemetry de docs/contracts/openapi/telemetry.yaml. */
public record TelemetryResponse(String vehicleId, String vehicleType, String zoneId, Integer batteryLevel,
                                @JsonInclude(JsonInclude.Include.NON_NULL) Location location, double odometerKm,
                                double kmSinceService, int ridesSinceService, String batteryAlert,
                                String lastReadingAt, String lastServiceAt) {

    public record Page(List<TelemetryResponse> items, String nextCursor) {
    }

    public record Results(List<Result> results) {
        static Results from(List<ReadingResult> results) {
            return new Results(results.stream()
                    .map(r -> new Result(r.vehicleId().value(), r.recordedAt().toString(), r.outcome())).toList());
        }
    }

    public record Result(String vehicleId, String recordedAt, String outcome) {
    }

    public static TelemetryResponse from(VehicleTelemetry vehicle) {
        VehicleTelemetry.Snapshot s = vehicle.snapshot();
        return new TelemetryResponse(s.vehicleId().value(), s.vehicleType().name(), s.zoneId().value(),
                s.batteryLevel(), s.location(), round(s.odometerKm()), round(vehicle.kmSinceService()),
                s.ridesSinceService(), s.batteryAlert().name(), text(s.lastReadingAt()), text(s.lastServiceAt()));
    }

    private static double round(double km) {
        return Math.round(km * 1000) / 1000.0;
    }

    private static String text(Instant instant) {
        return instant == null ? null : instant.toString();
    }
}
