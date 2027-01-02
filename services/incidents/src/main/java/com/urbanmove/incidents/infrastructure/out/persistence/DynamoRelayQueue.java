package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Pending;
import com.urbanmove.incidents.architecture.ports.out.Lookup;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue;
import com.urbanmove.incidents.infrastructure.logging.CorrelationScope;
import com.urbanmove.incidents.infrastructure.out.persistence.Item.UnreadableItemException;
import com.urbanmove.incidents.infrastructure.out.persistence.ItemReader.IndexQuery;
import com.urbanmove.incidents.infrastructure.out.persistence.TransactionRunner.RetryPause;
import com.urbanmove.incidents.infrastructure.out.persistence.TransactionRunner.TransactionResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Adaptador DynamoDB de la cola de relés pendientes. */
public final class DynamoRelayQueue implements RelayQueue {

    private static final Logger log = LoggerFactory.getLogger(DynamoRelayQueue.class);

    private final ItemReader items;
    private final TransactionRunner transactions;
    private final TableWrites writes;

    public DynamoRelayQueue(DynamoDbClient dynamo, String table) {
        this(new ItemReader(dynamo, table), new TransactionRunner(dynamo, RetryPause::sleepThread), table);
    }

    DynamoRelayQueue(ItemReader items, TransactionRunner transactions, String table) {
        this.items = Objects.requireNonNull(items, "items");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.writes = new TableWrites(Objects.requireNonNull(table, "table"));
    }

    /** Sigue leyendo la cola hasta reunir `limit`, para que los relés descartados no bloqueen a los demás. */
    @Override
    public List<Incident> findDue(Instant now, int limit) {
        List<Incident> due = new ArrayList<>();
        Iterator<RelayItem> relays = items.query(IndexQuery.relaysDue(now, limit)).map(RelayItem::new).iterator();
        while (due.size() < limit && relays.hasNext()) {
            readIncident(relays.next()).filter(incident -> isDue(incident, now)).ifPresent(due::add);
        }
        return List.copyOf(due);
    }

    /** El correlationId de la incidencia acompaña a los avisos que se registren mientras guarda. */
    @Override
    public SaveResult save(Incident incident, long expectedVersion) {
        try (CorrelationScope ignored = CorrelationScope.open(incident.report().correlationId())) {
            return resultOf(transactions.run(
                    List.of(writes.replaceIncident(incident, expectedVersion), writes.syncRelay(incident))));
        }
    }

    private static SaveResult resultOf(TransactionResult result) {
        return switch (result) {
            case TransactionResult.Committed ignored -> new SaveResult.Saved();
            case TransactionResult.Contended ignored -> new SaveResult.TransientConflict();
            case TransactionResult.GuardFailed(var guard, var cause) -> switch (guard) {
                case EXPECTED_VERSION -> new SaveResult.VersionConflict();
                case UNUSED_KEY, NEW_INCIDENT, UNCONDITIONAL -> throw cause;
            };
        };
    }

    /** Vacío si la incidencia no se puede leer: queda en el log y el resto de la cola continúa. */
    private Optional<Incident> readIncident(RelayItem relay) {
        try {
            return Optional.of(incidentOf(relay));
        } catch (UnreadableItemException unreadable) {
            log.atError()
                    .setCause(unreadable)
                    .addKeyValue("item", unreadable.key().value())
                    .log("Pending relay skipped because its incident cannot be read");
            return Optional.empty();
        }
    }

    private Incident incidentOf(RelayItem relay) {
        ItemKey key = ItemKey.ofIncident(relay.incidentId());
        return switch (items.find(key)) {
            case Lookup.Found<Item>(var item) -> new IncidentItem(item).toIncident();
            case Lookup.NotFound<Item> ignored ->
                    throw new UnreadableItemException(key, new IllegalStateException("the item does not exist"));
        };
    }

    /** El índice puede ir por detrás de la incidencia y ordena por milisegundos, así que se comprueba al leerla. */
    private static boolean isDue(Incident incident, Instant now) {
        return incident.relay() instanceof Pending pending && !now.isBefore(pending.dueAt());
    }
}
