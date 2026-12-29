package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import java.time.Instant;
import java.util.UUID;

/** Elemento `IDEMPOTENCY#`: petición ya aplicada, que DynamoDB borra al caducar. */
record IdempotencyItem(Item item) {

    static IdempotencyItem of(IdempotencyRecord idempotency, Instant expiresAt) {
        return new IdempotencyItem(Item.of(ItemKey.ofIdempotency(idempotency.key()))
                .with(Attribute.FINGERPRINT, idempotency.fingerprint())
                .with(Attribute.INCIDENT_ID, idempotency.incidentId().value())
                .with(Attribute.EXPIRES_AT, expiresAt.getEpochSecond()));
    }

    IdempotencyRecord toRecord(UUID key) {
        return item.read(stored -> new IdempotencyRecord(
                key,
                stored.text(Attribute.FINGERPRINT),
                new IncidentId(stored.text(Attribute.INCIDENT_ID))));
    }
}
