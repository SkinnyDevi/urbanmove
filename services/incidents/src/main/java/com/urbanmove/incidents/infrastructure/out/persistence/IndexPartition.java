package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;

/** Partición de un índice: incidencias por estado o por usuario, o relés pendientes. */
record IndexPartition(SecondaryIndex index, String value) {

    static IndexPartition ofState(IncidentFilter.State state) {
        return new IndexPartition(SecondaryIndex.GSI1, "STATUS#" + state.name());
    }

    static IndexPartition ofReporter(UserId userId) {
        return new IndexPartition(SecondaryIndex.GSI2, "USER#" + userId.value());
    }

    static IndexPartition ofPendingRelays() {
        return new IndexPartition(SecondaryIndex.GSI1, "RELAY");
    }

    boolean canExist() {
        return KeyLimit.PARTITION.admits(value);
    }
}
