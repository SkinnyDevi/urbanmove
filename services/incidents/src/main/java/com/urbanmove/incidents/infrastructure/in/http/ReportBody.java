package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import java.util.Optional;

/** Cuerpo de `POST /incidents`. */
record ReportBody(
        VehicleId vehicleId, IncidentType type, IncidentDescription description, Optional<Location> location) {

    static Parsed<ReportBody> parse(JsonFields body) {
        Parsed<JsonFields> known = body.onlyWith("vehicleId", "type", "description", "location");
        Parsed<VehicleId> vehicleId = body.text("vehicleId", VehicleId::parse);
        Parsed<IncidentType> type = body.text("type", NamedValues.incidentTypes()::parse);
        Parsed<IncidentDescription> description = body.text("description", IncidentDescription::parse);
        Parsed<LocationField> location = LocationField.parse(body);
        if (known instanceof Parsed.Valid<JsonFields>
                && vehicleId instanceof Parsed.Valid<VehicleId>(var validId)
                && type instanceof Parsed.Valid<IncidentType>(var validType)
                && description instanceof Parsed.Valid<IncidentDescription>(var validDescription)
                && location instanceof Parsed.Valid<LocationField>(var validLocation)) {
            return new Parsed.Valid<>(new ReportBody(validId, validType, validDescription, validLocation.value()));
        }
        return new Parsed.Invalid<>(Parsed.errorsOf(known, vehicleId, type, description, location));
    }
}
