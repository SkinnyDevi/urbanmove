package com.urbanmove.acquisitions.unit;

import com.urbanmove.acquisitions.application.DuplicateRequestException;
import com.urbanmove.acquisitions.application.port.AcquisitionReader;
import com.urbanmove.acquisitions.application.port.AcquisitionWriter;
import com.urbanmove.acquisitions.application.port.IdempotencyRecord;
import com.urbanmove.acquisitions.application.port.IdempotencyStore;
import com.urbanmove.acquisitions.application.port.OutgoingEvent;
import com.urbanmove.acquisitions.domain.Acquisition;
import com.urbanmove.acquisitions.domain.AcquisitionId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Almacén en memoria con las mismas condiciones que el repositorio DynamoDB. */
final class InMemoryAcquisitionStore implements AcquisitionReader, AcquisitionWriter, IdempotencyStore {
    final Map<AcquisitionId, Acquisition> acquisitions = new HashMap<>();
    private final Map<String, IdempotencyRecord> idempotency = new HashMap<>();
    final List<OutgoingEvent> outbox = new ArrayList<>();

    @Override
    public synchronized Optional<Acquisition> findById(AcquisitionId id) {
        return Optional.ofNullable(acquisitions.get(id));
    }

    @Override
    public synchronized void create(Acquisition acquisition, IdempotencyRecord record, List<OutgoingEvent> events) {
        if (idempotency.containsKey(record.key())) {
            throw new DuplicateRequestException(record.key());
        }
        acquisitions.put(acquisition.acquisitionId(), acquisition);
        idempotency.put(record.key(), record);
        outbox.addAll(events);
    }

    @Override
    public synchronized Optional<IdempotencyRecord> find(String key) {
        return Optional.ofNullable(idempotency.get(key));
    }
}
