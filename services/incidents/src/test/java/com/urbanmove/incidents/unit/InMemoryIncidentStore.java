package com.urbanmove.incidents.unit;

import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.Open;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import com.urbanmove.incidents.architecture.model.relay.Pending;
import com.urbanmove.incidents.architecture.ports.out.Lookup;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentWriter;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Persistencia en memoria con las mismas condiciones atómicas que las transacciones de DynamoDB. */
class InMemoryIncidentStore implements IdempotencyStore, IncidentReader, IncidentWriter, RelayQueue {

    private final Map<IncidentId, Incident> incidents = new HashMap<>();
    private final Map<UUID, IdempotencyRecord> keys = new HashMap<>();
    private final Rivals beforeWrites = new Rivals();
    private final Rivals beforeReads = new Rivals();
    private int transientConflicts;

    /** Ejecuta `rival` justo antes de la siguiente escritura que no tenga ya otro rival. */
    void beforeNextWrite(Runnable rival) {
        beforeWrites.add(rival);
    }

    /** Ejecuta `rival` justo antes de la siguiente lectura por id que no tenga ya otro rival. */
    void beforeNextRead(Runnable rival) {
        beforeReads.add(rival);
    }

    void failNextWrites(int count) {
        transientConflicts = count;
    }

    synchronized void put(Incident incident) {
        incidents.put(incident.report().incidentId(), incident);
    }

    synchronized Incident only() {
        if (incidents.size() != 1) {
            throw new AssertionError("Expected one incident but found " + incidents.size());
        }
        return incidents.values().iterator().next();
    }

    synchronized boolean isEmpty() {
        return incidents.isEmpty() && keys.isEmpty();
    }

    @Override
    public synchronized Lookup<IdempotencyRecord> find(UUID key) {
        return lookup(keys.get(key));
    }

    @Override
    public Lookup<Incident> findById(IncidentId incidentId) {
        beforeReads.runNext();
        synchronized (this) {
            return lookup(incidents.get(incidentId));
        }
    }

    @Override
    public synchronized ListResult list(IncidentFilter filter, PageRequest page) {
        if (page.cursor().isPresent()) {
            return new ListResult.InvalidCursor();
        }
        List<Incident> found = incidents.values().stream()
                .filter(new FilterMatch(filter)::accepts)
                .sorted(Comparator.comparing((Incident incident) -> incident.report().reportedAt()).reversed())
                .limit(page.limit().value())
                .toList();
        return new ListResult.Listed(new IncidentPage(found, Optional.empty()));
    }

    @Override
    public CreateResult create(Open incident, IdempotencyRecord idempotency) {
        beforeWrites.runNext();
        synchronized (this) {
            if (hasTransientConflict()) {
                return new TransientConflict();
            }
            if (keys.putIfAbsent(idempotency.key(), idempotency) != null) {
                return new KeyAlreadyUsed();
            }
            put(incident);
            return new IncidentWriter.Saved();
        }
    }

    @Override
    public UpdateResult update(Incident incident, long expectedVersion, IdempotencyRecord idempotency) {
        beforeWrites.runNext();
        synchronized (this) {
            if (hasTransientConflict()) {
                return new TransientConflict();
            }
            if (keys.containsKey(idempotency.key())) {
                return new KeyAlreadyUsed();
            }
            if (!hasVersion(incident, expectedVersion)) {
                return new VersionConflict();
            }
            keys.put(idempotency.key(), idempotency);
            put(incident);
            return new IncidentWriter.Saved();
        }
    }

    @Override
    public synchronized List<Incident> findDue(Instant now, int limit) {
        return incidents.values().stream()
                .filter(incident -> incident.relay() instanceof Pending pending && !now.isBefore(pending.dueAt()))
                .sorted(Comparator.comparing(incident -> ((Pending) incident.relay()).dueAt()))
                .limit(limit)
                .toList();
    }

    @Override
    public SaveResult save(Incident incident, long expectedVersion) {
        beforeWrites.runNext();
        synchronized (this) {
            if (hasTransientConflict()) {
                return new SaveResult.TransientConflict();
            }
            if (!hasVersion(incident, expectedVersion)) {
                return new SaveResult.VersionConflict();
            }
            put(incident);
            return new SaveResult.Saved();
        }
    }

    private boolean hasTransientConflict() {
        return transientConflicts > 0 && transientConflicts-- > 0;
    }

    private boolean hasVersion(Incident incident, long expectedVersion) {
        return incidents.get(incident.report().incidentId()).version() == expectedVersion;
    }

    private static <T> Lookup<T> lookup(T value) {
        return value == null ? new Lookup.NotFound<>() : new Lookup.Found<>(value);
    }
}
