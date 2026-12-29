package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import java.util.List;
import java.util.stream.Stream;

/** Particiones que hay que consultar para unos filtros y condición que aplica DynamoDB en ellas. */
record IncidentSearch(IncidentFilter filter) {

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
