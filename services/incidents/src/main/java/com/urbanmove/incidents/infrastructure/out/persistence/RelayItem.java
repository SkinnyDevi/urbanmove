package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Failed;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Pending;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Sending;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Waiting;
import com.urbanmove.incidents.infrastructure.out.persistence.Item.Attribute;
import com.urbanmove.incidents.infrastructure.out.persistence.ItemReader.IndexPartition;
import java.time.Instant;
import java.util.Optional;

/** Elemento `RELAY#`: existe solo mientras el relé está pendiente, ordenado por vencimiento. */
record RelayItem(Item item) {

    static RelayItem of(IncidentId incidentId, Pending relay) {
        SortKey position = new SortKey(relay.dueAt(), incidentId);
        return new RelayItem(Item.of(ItemKey.ofRelay(incidentId))
                .in(IndexPartition.ofPendingRelays(), position.text())
                .with(Attribute.INCIDENT_ID, incidentId.value()));
    }

    IncidentId incidentId() {
        return item.read(stored -> new IncidentId(stored.text(Attribute.INCIDENT_ID)));
    }

    /** Atributos con el estado del relé dentro de la incidencia. */
    record RelayAttributes(Item item) {

        static RelayAttributes of(MaintenanceRelay relay) {
            return new RelayAttributes(switch (relay) {
                case NotApplicable ignored -> in(State.NOT_APPLICABLE);
                case Queued(var since) -> in(State.QUEUED).with(Attribute.RELAY_DUE_AT, since);
                case Sending(var attempt, var leaseUntil, var lastError) -> attempted(State.SENDING, attempt)
                        .with(Attribute.RELAY_DUE_AT, leaseUntil)
                        .and(lastError.map(RelayAttributes::failure).orElse(Item.EMPTY));
                case Waiting(var attempts, var lastError, var retryAt) -> attempted(State.WAITING, attempts)
                        .with(Attribute.RELAY_DUE_AT, retryAt)
                        .and(failure(lastError));
                case Relaunched(var since) -> in(State.RELAUNCHED).with(Attribute.RELAY_DUE_AT, since);
                case Linked(var orderId, var attempts) -> attempted(State.LINKED, attempts)
                        .with(Attribute.MAINTENANCE_ORDER_ID, orderId.value());
                case Failed(var attempts, var error) -> attempted(State.FAILED, attempts).and(failure(error));
            });
        }

        MaintenanceRelay toRelay() {
            return switch (State.valueOf(item.text(Attribute.RELAY_STATE))) {
                case NOT_APPLICABLE -> new NotApplicable();
                case QUEUED -> new Queued(dueAt());
                case SENDING -> new Sending(attempts(), dueAt(), optionalError());
                case WAITING -> new Waiting(attempts(), error(), dueAt());
                case RELAUNCHED -> new Relaunched(dueAt());
                case LINKED -> new Linked(
                        new MaintenanceOrderId(item.text(Attribute.MAINTENANCE_ORDER_ID)), attempts());
                case FAILED -> new Failed(attempts(), error());
            };
        }

        private static Item in(State state) {
            return Item.EMPTY.with(Attribute.RELAY_STATE, state.name());
        }

        private static Item attempted(State state, int attempts) {
            return in(state).with(Attribute.RELAY_ATTEMPTS, attempts);
        }

        private static Item failure(RelayError error) {
            return Item.EMPTY.with(Attribute.RELAY_LAST_ERROR, error.text());
        }

        private int attempts() {
            return item.intNumber(Attribute.RELAY_ATTEMPTS);
        }

        private Instant dueAt() {
            return item.instant(Attribute.RELAY_DUE_AT);
        }

        private RelayError error() {
            return new RelayError(item.text(Attribute.RELAY_LAST_ERROR));
        }

        private Optional<RelayError> optionalError() {
            return item.hasAny(Attribute.RELAY_LAST_ERROR) ? Optional.of(error()) : Optional.empty();
        }

        /** Nombre con el que se guarda cada estado del relé. */
        private enum State {
            NOT_APPLICABLE,
            QUEUED,
            SENDING,
            WAITING,
            RELAUNCHED,
            LINKED,
            FAILED
        }
    }
}
