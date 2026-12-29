package com.urbanmove.incidents.infrastructure.in.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.architecture.model.ParseResult;
import com.urbanmove.incidents.architecture.model.incident.Location;
import java.util.Optional;
import java.util.function.DoubleFunction;

/** Campo `location` del reporte: puede faltar, pero si está debe ser un objeto con sus dos coordenadas. */
record LocationField(Optional<Location> value) {

    private static final String NAME = "location";

    static Parsed<LocationField> parse(JsonFields report) {
        JsonNode sent = report.node().path(NAME);
        return sent.isMissingNode()
                ? new Parsed.Valid<>(new LocationField(Optional.empty()))
                : JsonFields.of(NAME, sent).then(LocationField::parseCoordinates);
    }

    /** Comprueba cada coordenada por separado para informar de las dos a la vez. */
    private static Parsed<LocationField> parseCoordinates(JsonFields fields) {
        Parsed<JsonFields> known = fields.onlyWith("lat", "lon");
        Parsed<Location> lat = coordinate(fields, "lat", value -> Location.parse(value, 0));
        Parsed<Location> lon = coordinate(fields, "lon", value -> Location.parse(0, value));
        if (known instanceof Parsed.Valid<JsonFields>
                && lat instanceof Parsed.Valid<Location>(var onMeridian)
                && lon instanceof Parsed.Valid<Location>(var onEquator)) {
            Location location = new Location(onMeridian.lat(), onEquator.lon());
            return new Parsed.Valid<>(new LocationField(Optional.of(location)));
        }
        return new Parsed.Invalid<>(Parsed.errorsOf(known, lat, lon));
    }

    private static Parsed<Location> coordinate(
            JsonFields fields, String axis, DoubleFunction<ParseResult<Location>> parser) {
        String field = NAME + "." + axis;
        JsonNode value = fields.node().path(axis);
        if (value.isMissingNode()) {
            return Parsed.invalid(field, "is required");
        }
        return value.isNumber()
                ? Parsed.of(field, parser.apply(value.doubleValue()))
                : Parsed.invalid(field, "must be a number");
    }
}
