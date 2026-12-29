package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.relay.Pending;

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
}
