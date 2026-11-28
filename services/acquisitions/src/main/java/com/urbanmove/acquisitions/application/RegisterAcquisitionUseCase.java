package com.urbanmove.acquisitions.application;

import com.urbanmove.acquisitions.application.port.AcquisitionReader;
import com.urbanmove.acquisitions.application.port.AcquisitionWriter;
import com.urbanmove.acquisitions.application.port.EventDispatcher;
import com.urbanmove.acquisitions.application.port.IdempotencyRecord;
import com.urbanmove.acquisitions.application.port.IdempotencyStore;
import com.urbanmove.acquisitions.application.port.OutgoingEvent;
import com.urbanmove.acquisitions.application.port.ZoneCatalog;
import com.urbanmove.acquisitions.domain.Acquisition;
import com.urbanmove.acquisitions.domain.AcquisitionId;
import com.urbanmove.acquisitions.domain.VehicleId;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Caso de uso: registrar una compra, dar un vehicleId a cada vehículo y publicar sus VehiclePurchased. */
public final class RegisterAcquisitionUseCase {
    private static final Logger log = LoggerFactory.getLogger(RegisterAcquisitionUseCase.class);

    private final AcquisitionReader reader;
    private final AcquisitionWriter writer;
    private final IdempotencyStore idempotency;
    private final ZoneCatalog zones;
    private final EventDispatcher dispatcher;
    private final Supplier<AcquisitionId> acquisitionIds;
    private final Supplier<VehicleId> vehicleIds;
    private final Supplier<UUID> eventIds;
    private final Clock clock;

    public RegisterAcquisitionUseCase(AcquisitionReader reader, AcquisitionWriter writer, IdempotencyStore idempotency,
                                      ZoneCatalog zones, EventDispatcher dispatcher,
                                      Supplier<AcquisitionId> acquisitionIds, Supplier<VehicleId> vehicleIds,
                                      Supplier<UUID> eventIds, Clock clock) {
        this.reader = Objects.requireNonNull(reader);
        this.writer = Objects.requireNonNull(writer);
        this.idempotency = Objects.requireNonNull(idempotency);
        this.zones = Objects.requireNonNull(zones);
        this.dispatcher = Objects.requireNonNull(dispatcher);
        this.acquisitionIds = Objects.requireNonNull(acquisitionIds);
        this.vehicleIds = Objects.requireNonNull(vehicleIds);
        this.eventIds = Objects.requireNonNull(eventIds);
        this.clock = Objects.requireNonNull(clock);
    }

    public CommandResult execute(RegisterAcquisitionCommand command) {
        Optional<CommandResult> done = previous(command);
        if (done.isPresent()) {
            return done.get();
        }
        if (!zones.exists(command.purchase().initialZone(), command.bearer(), command.correlationId())) {
            throw new UnknownZoneException(command.purchase().initialZone());
        }
        List<VehicleId> ids = Stream.generate(vehicleIds).limit(command.purchase().quantity()).toList();
        Acquisition acquisition = Acquisition.register(acquisitionIds.get(), command.purchase(), ids,
                command.registeredBy(), clock.instant());
        List<OutgoingEvent> events = acquisition.pullDomainEvents().stream()
                .map(event -> new OutgoingEvent(eventIds.get(), command.correlationId(), event)).toList();
        try {
            writer.create(acquisition, new IdempotencyRecord(command.idempotencyKey(), command.fingerprint(),
                    acquisition.acquisitionId()), events);
        } catch (DuplicateRequestException e) {
            return previous(command).orElseThrow(() -> e);
        }
        log.atInfo().addKeyValue("acquisitionId", acquisition.acquisitionId().value())
                .addKeyValue("vehicles", ids.size())
                .addKeyValue("zoneId", command.purchase().initialZone().value())
                .log("Acquisition registered");
        dispatcher.dispatch(events);
        return new CommandResult(acquisition, false);
    }

    private Optional<CommandResult> previous(RegisterAcquisitionCommand command) {
        return idempotency.find(command.idempotencyKey()).map(record -> {
            if (!record.fingerprint().equals(command.fingerprint())) {
                throw new IdempotencyKeyReusedException(command.idempotencyKey());
            }
            log.atInfo().addKeyValue("acquisitionId", record.acquisitionId().value()).log("Duplicate request ignored");
            return new CommandResult(reader.findById(record.acquisitionId())
                    .orElseThrow(() -> new AcquisitionNotFoundException(record.acquisitionId())), true);
        });
    }
}
