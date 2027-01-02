package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.type.IncidentType;
import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import com.urbanmove.incidents.architecture.ports.out.Lookup;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader;
import com.urbanmove.incidents.infrastructure.out.persistence.Item.Attribute;
import com.urbanmove.incidents.infrastructure.out.persistence.ItemReader.IndexPartition;
import com.urbanmove.incidents.infrastructure.out.persistence.ItemReader.IndexQuery;
import com.urbanmove.incidents.infrastructure.out.persistence.SortKey.ListCursor;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.stream.Stream;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Adaptador DynamoDB de lectura de incidencias, por id y en listados paginados. */
public final class DynamoIncidentReader implements IncidentReader {

    private static final int MIN_BATCH_SIZE = 100;

    private final ItemReader items;

    public DynamoIncidentReader(DynamoDbClient dynamo, String table) {
        this.items = new ItemReader(dynamo, table);
    }

    @Override
    public Lookup<Incident> findById(IncidentId incidentId) {
        return switch (items.find(ItemKey.ofIncident(incidentId))) {
            case Lookup.Found<Item>(var item) -> new Lookup.Found<>(new IncidentItem(item).toIncident());
            case Lookup.NotFound<Item> ignored -> new Lookup.NotFound<>();
        };
    }

    @Override
    public ListResult list(IncidentFilter filter, PageRequest page) {
        IncidentSearch search = new IncidentSearch(filter);
        int limit = page.limit().value();
        if (page.cursor().isEmpty()) {
            return new ListResult.Listed(pageBefore(Optional.empty(), search, limit));
        }
        return switch (ListCursor.decode(page.cursor().get())) {
            case Valid<ListCursor>(var cursor) ->
                    new ListResult.Listed(pageBefore(Optional.of(cursor.position()), search, limit));
            case Invalid<ListCursor> ignored -> new ListResult.InvalidCursor();
        };
    }

    /** Busca una incidencia más de las pedidas para saber si queda otra página. */
    private IncidentPage pageBefore(Optional<SortKey> before, IncidentSearch search, int limit) {
        int batchSize = Math.max(limit + 1, MIN_BATCH_SIZE);
        List<Iterator<Incident>> partitions = search.partitions().stream()
                .map(partition -> IndexQuery.newestFirst(partition, before, search.condition(), batchSize))
                .map(this::incidentsIn)
                .toList();
        List<Incident> found = new IncidentMerge(partitions).first(limit + 1);
        if (found.size() <= limit) {
            return new IncidentPage(found, Optional.empty());
        }
        List<Incident> items = found.subList(0, limit);
        ListCursor next = new ListCursor(SortKey.of(items.getLast().report()));
        return new IncidentPage(items, Optional.of(next.encode()));
    }

    private Iterator<Incident> incidentsIn(IndexQuery query) {
        return items.query(query).map(item -> new IncidentItem(item).toIncident()).iterator();
    }

    /** Particiones que hay que consultar para unos filtros y condición que aplica DynamoDB en ellas. */
    private record IncidentSearch(IncidentFilter filter) {

        List<IndexPartition> partitions() {
            return filter.userId()
                    .map(userId -> List.of(IndexPartition.ofReporter(userId)))
                    .orElseGet(this::statePartitions);
        }

        Expression condition() {
            Expression details = Expression.equalIfPresent(Attribute.TYPE, filter.type().map(IncidentType::name))
                    .and(Expression.equalIfPresent(Attribute.VEHICLE_ID, filter.vehicleId().map(VehicleId::value)))
                    .and(Expression.equalIfPresent(Attribute.ZONE_ID, filter.zoneId().map(ZoneId::value)))
                    .and(Expression.equalIfPresent(Attribute.TECHNICIAN_ID, filter.technicianId().map(UserId::value)));
            return filter.userId().isPresent() ? details.and(requestedStates()) : details;
        }

        private Expression requestedStates() {
            return Expression.anyOf(Attribute.STATUS, filter.states().stream().map(Enum::name).toList());
        }

        /** En el orden del ciclo de vida, para no perder una incidencia que avanza entre dos consultas. */
        private List<IndexPartition> statePartitions() {
            return Stream.of(IncidentFilter.State.values())
                    .filter(state -> filter.states().isEmpty() || filter.states().contains(state))
                    .map(IndexPartition::ofState)
                    .toList();
        }
    }

    /** Mezcla por fecha de varias particiones, cada una con las incidencias más recientes primero. */
    private record IncidentMerge(List<Iterator<Incident>> partitions) {

        /** Una incidencia repetida en dos particiones porque cambió de estado sale una vez, con su última versión. */
        List<Incident> first(int count) {
            PriorityQueue<Head> heads = new PriorityQueue<>();
            partitions.forEach(partition -> addNext(partition, heads));
            Map<IncidentId, Incident> merged = new LinkedHashMap<>();
            while (!heads.isEmpty()) {
                Head newest = heads.poll();
                merged.putIfAbsent(newest.incident().report().incidentId(), newest.incident());
                if (merged.size() == count) {
                    break;
                }
                addNext(newest.rest(), heads);
            }
            return List.copyOf(merged.values());
        }

        private static void addNext(Iterator<Incident> partition, PriorityQueue<Head> heads) {
            if (partition.hasNext()) {
                heads.add(new Head(partition.next(), partition));
            }
        }

        /** Siguiente incidencia de una partición y las que quedan detrás. */
        private record Head(Incident incident, Iterator<Incident> rest) implements Comparable<Head> {

            private static final Comparator<Head> NEWEST_FIRST =
                    Comparator.comparing(Head::position).thenComparing(head -> head.incident().version()).reversed();

            private SortKey position() {
                return SortKey.of(incident.report());
            }

            @Override
            public int compareTo(Head other) {
                return NEWEST_FIRST.compare(this, other);
            }
        }
    }
}
