package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Pending;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import com.urbanmove.incidents.infrastructure.out.persistence.DynamoIdempotencyStore.IdempotencyItem;
import com.urbanmove.incidents.infrastructure.out.persistence.Item.Attribute;
import java.time.Instant;
import software.amazon.awssdk.services.dynamodb.model.Delete;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;

/** Escrituras que forman las transacciones sobre una tabla. */
record TableWrites(String table) {

    GuardedWrite useKey(IdempotencyRecord idempotency, Instant expiresAt) {
        Item item = IdempotencyItem.of(idempotency, expiresAt).item();
        return put(GuardedWrite.Guard.UNUSED_KEY, item, Expression.absent(Attribute.PK));
    }

    GuardedWrite createIncident(Open incident) {
        Item item = IncidentItem.of(incident).item();
        return put(GuardedWrite.Guard.NEW_INCIDENT, item, Expression.absent(Attribute.PK));
    }

    GuardedWrite replaceIncident(Incident incident, long expectedVersion) {
        Item item = IncidentItem.of(incident).item();
        Expression sameVersion = Expression.equal(Attribute.VERSION, expectedVersion);
        return put(GuardedWrite.Guard.EXPECTED_VERSION, item, sameVersion);
    }

    GuardedWrite enqueueRelay(IncidentId incidentId, Pending relay) {
        Put put = Put.builder().tableName(table).item(RelayItem.of(incidentId, relay).item().values()).build();
        return unconditional(TransactWriteItem.builder().put(put).build());
    }

    /** Deja `RELAY#` igual que el relé de la incidencia: guardado si está pendiente y borrado si no. */
    GuardedWrite syncRelay(Incident incident) {
        IncidentId incidentId = incident.report().incidentId();
        return incident.relay() instanceof Pending pending
                ? enqueueRelay(incidentId, pending)
                : dequeueRelay(incidentId);
    }

    private GuardedWrite dequeueRelay(IncidentId incidentId) {
        Item key = Item.of(ItemKey.ofRelay(incidentId));
        Delete delete = Delete.builder().tableName(table).key(key.values()).build();
        return unconditional(TransactWriteItem.builder().delete(delete).build());
    }

    private GuardedWrite put(GuardedWrite.Guard guard, Item item, Expression condition) {
        Put.Builder put = Put.builder()
                .tableName(table)
                .item(item.values())
                .conditionExpression(condition.text())
                .expressionAttributeNames(condition.names());
        if (!condition.values().isEmpty()) {
            put.expressionAttributeValues(condition.values());
        }
        return new GuardedWrite(guard, TransactWriteItem.builder().put(put.build()).build());
    }

    private static GuardedWrite unconditional(TransactWriteItem request) {
        return new GuardedWrite(GuardedWrite.Guard.UNCONDITIONAL, request);
    }

    /** Escritura dentro de una transacción y la condición que la protege. */
    record GuardedWrite(Guard guard, TransactWriteItem request) {

        /** Condición de una escritura; si fallan varias, cuenta la que se declara antes. */
        enum Guard {
            UNUSED_KEY,
            NEW_INCIDENT,
            EXPECTED_VERSION,
            UNCONDITIONAL
        }
    }
}
