package com.urbanmove.incidents.unit;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import com.urbanmove.incidents.architecture.model.incident.handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.handling.Handling;
import com.urbanmove.incidents.architecture.model.incident.handling.Unassigned;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.InProgress;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.IncidentReport;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Rejected;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Resolved;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Pending;
import com.urbanmove.incidents.architecture.ports.out.Lookup;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentWriter;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
        return new InMemoryListing(List.copyOf(incidents.values())).list(filter, page);
    }

    @Override
    public CreateResult create(Open incident, IdempotencyRecord idempotency) {
        beforeWrites.runNext();
        synchronized (this) {
            if (hasTransientConflict()) {
                return new TransientConflict();
            }
            if (keys.containsKey(idempotency.key())) {
                return new KeyAlreadyUsed();
            }
            if (incidents.containsKey(incident.report().incidentId())) {
                throw new IllegalStateException("The incident already exists");
            }
            keys.put(idempotency.key(), idempotency);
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
                .sorted(Comparator
                        .comparing(InMemoryIncidentStore::dueMillisecond)
                        .thenComparing(InMemoryListing::idOf))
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
        return Optional.ofNullable(incidents.get(incident.report().incidentId()))
                .filter(stored -> stored.version() == expectedVersion)
                .isPresent();
    }

    private static Instant dueMillisecond(Incident incident) {
        return ((Pending) incident.relay()).dueAt().truncatedTo(ChronoUnit.MILLIS);
    }

    private static <T> Lookup<T> lookup(T value) {
        return value == null ? new Lookup.NotFound<>() : new Lookup.Found<>(value);
    }

    /** Listado en memoria con el orden y la paginación de los índices; el cursor es el último id devuelto. */
    private record InMemoryListing(List<Incident> snapshot) {

        private static final Comparator<Incident> NEWEST_FIRST = Comparator
                .comparing(InMemoryListing::reportedMillisecond)
                .thenComparing(InMemoryListing::idOf)
                .reversed();

        ListResult list(IncidentFilter filter, PageRequest page) {
            List<Incident> sorted = snapshot.stream().sorted(NEWEST_FIRST).toList();
            if (page.cursor().isEmpty()) {
                return pageOf(sorted, filter, page.limit().value());
            }
            int last = sorted.stream().map(InMemoryListing::idOf).toList().indexOf(page.cursor().get());
            return last < 0
                    ? new ListResult.InvalidCursor()
                    : pageOf(sorted.subList(last + 1, sorted.size()), filter, page.limit().value());
        }

        static String idOf(Incident incident) {
            return incident.report().incidentId().value();
        }

        private static Instant reportedMillisecond(Incident incident) {
            return incident.report().reportedAt().truncatedTo(ChronoUnit.MILLIS);
        }

        private static ListResult pageOf(List<Incident> candidates, IncidentFilter filter, int limit) {
            List<Incident> matching = candidates.stream().filter(new FilterMatch(filter)::accepts).toList();
            if (matching.size() <= limit) {
                return new ListResult.Listed(new IncidentPage(matching, Optional.empty()));
            }
            List<Incident> items = matching.subList(0, limit);
            return new ListResult.Listed(new IncidentPage(items, Optional.of(idOf(items.getLast()))));
        }
    }

    /** Aplica todos los filtros del listado, como hará la consulta real. */
    private record FilterMatch(IncidentFilter filter) {

        boolean accepts(Incident incident) {
            IncidentReport report = incident.report();
            return (filter.states().isEmpty() || filter.states().contains(stateOf(incident)))
                    && matches(filter.type(), report.type())
                    && matches(filter.vehicleId(), report.vehicle().vehicleId())
                    && matches(filter.zoneId(), report.vehicle().zoneId())
                    && matches(filter.userId(), report.userId())
                    && (filter.technicianId().isEmpty() || filter.technicianId().equals(technicianOf(incident)));
        }

        private static <T> boolean matches(Optional<T> wanted, T actual) {
            return wanted.isEmpty() || wanted.get().equals(actual);
        }

        private static IncidentFilter.State stateOf(Incident incident) {
            return switch (incident) {
                case Open ignored -> IncidentFilter.State.OPEN;
                case InProgress ignored -> IncidentFilter.State.IN_PROGRESS;
                case Resolved ignored -> IncidentFilter.State.RESOLVED;
                case Rejected ignored -> IncidentFilter.State.REJECTED;
            };
        }

        private static Optional<UserId> technicianOf(Incident incident) {
            return switch (incident) {
                case Open ignored -> Optional.empty();
                case InProgress inProgress -> Optional.of(inProgress.assigned().technicianId());
                case Resolved resolved -> Optional.of(resolved.assigned().technicianId());
                case Rejected rejected -> technicianIn(rejected.handling());
            };
        }

        private static Optional<UserId> technicianIn(Handling handling) {
            return switch (handling) {
                case Unassigned ignored -> Optional.empty();
                case Assigned assigned -> Optional.of(assigned.technicianId());
            };
        }
    }
}
