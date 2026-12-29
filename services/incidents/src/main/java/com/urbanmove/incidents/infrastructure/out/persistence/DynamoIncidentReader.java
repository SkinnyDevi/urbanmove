package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.ParseResult;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import com.urbanmove.incidents.architecture.ports.out.Lookup;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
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
            case ParseResult.Valid<ListCursor>(var cursor) ->
                    new ListResult.Listed(pageBefore(Optional.of(cursor.position()), search, limit));
            case ParseResult.Invalid<ListCursor> ignored -> new ListResult.InvalidCursor();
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
}
