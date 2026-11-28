package com.urbanmove.telemetry.application;

import com.urbanmove.telemetry.application.port.EventDispatcher;
import com.urbanmove.telemetry.application.port.OutgoingEvent;
import com.urbanmove.telemetry.application.port.ReadingWriter;
import com.urbanmove.telemetry.application.port.TelemetryReader;
import com.urbanmove.telemetry.domain.BatteryPolicy;
import com.urbanmove.telemetry.domain.Reading;
import com.urbanmove.telemetry.domain.ReadingOutcome;
import com.urbanmove.telemetry.domain.VehicleTelemetry;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Caso de uso: aplicar un lote de lecturas y publicar VehicleBatteryLow al cruzar el umbral. */
public final class RecordReadingsUseCase {
    private static final Logger log = LoggerFactory.getLogger(RecordReadingsUseCase.class);
    private static final int MAX_ATTEMPTS = 3;

    private final TelemetryReader reader;
    private final ReadingWriter writer;
    private final EventDispatcher dispatcher;
    private final BatteryPolicy policy;
    private final Supplier<UUID> eventIds;

    public RecordReadingsUseCase(TelemetryReader reader, ReadingWriter writer, EventDispatcher dispatcher,
                                 BatteryPolicy policy, Supplier<UUID> eventIds) {
        this.reader = Objects.requireNonNull(reader);
        this.writer = Objects.requireNonNull(writer);
        this.dispatcher = Objects.requireNonNull(dispatcher);
        this.policy = Objects.requireNonNull(policy);
        this.eventIds = Objects.requireNonNull(eventIds);
    }

    public List<ReadingResult> execute(List<Reading> readings, String correlationId) {
        List<ReadingResult> results = new ArrayList<>();
        for (Reading reading : readings) {
            results.add(new ReadingResult(reading.vehicleId(), reading.recordedAt(), record(reading, correlationId)));
        }
        return results;
    }

    private String record(Reading reading, String correlationId) {
        for (int attempt = 1; ; attempt++) {
            Optional<VehicleTelemetry> found = reader.findById(reading.vehicleId());
            if (found.isEmpty()) {
                return ReadingResult.UNKNOWN_VEHICLE;
            }
            VehicleTelemetry vehicle = found.get();
            long expectedVersion = vehicle.version();
            ReadingOutcome outcome = vehicle.record(reading, policy);
            if (outcome == ReadingOutcome.OUT_OF_ORDER || outcome == ReadingOutcome.INVALID_ODOMETER) {
                return outcome.name();
            }
            List<OutgoingEvent> events = vehicle.pullDomainEvents().stream()
                    .map(event -> new OutgoingEvent(eventIds.get(), correlationId, event)).toList();
            try {
                writer.save(vehicle, expectedVersion, events);
            } catch (ConcurrentUpdateException e) {
                if (attempt < MAX_ATTEMPTS) {
                    continue;
                }
                throw e;
            }
            if (!events.isEmpty()) {
                log.atInfo().addKeyValue("vehicleId", reading.vehicleId().value())
                        .addKeyValue("batteryLevel", reading.batteryLevel())
                        .log("Battery low detected");
                dispatcher.dispatch(events);
            }
            return outcome.name();
        }
    }
}
