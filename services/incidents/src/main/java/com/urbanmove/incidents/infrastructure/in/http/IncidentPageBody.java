package com.urbanmove.incidents.infrastructure.in.http;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;

/** Esquema `IncidentPage` del contrato; `nextCursor` es null en la última página. */
record IncidentPageBody(IncidentPage page) {

    ObjectNode toJson() {
        ObjectNode body = JsonNodeFactory.instance.objectNode();
        ArrayNode items = body.putArray("items");
        for (Incident incident : page.items()) {
            items.add(new IncidentBody(incident).toJson());
        }
        return body.put("nextCursor", page.nextCursor().orElse(null));
    }
}
