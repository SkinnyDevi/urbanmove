package com.urbanmove.incidents.infrastructure.in.http;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.urbanmove.incidents.architecture.model.access.caller.Caller;
import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.incident.type.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.type.WithOrder;
import com.urbanmove.incidents.architecture.model.incident.type.WithoutOrder;
import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.ParseResult;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.infrastructure.http.CanonicalUuid;
import com.urbanmove.incidents.infrastructure.http.CorrelationFilter;
import com.urbanmove.incidents.infrastructure.in.http.parsing.Parsed;
import com.urbanmove.incidents.infrastructure.in.http.parsing.ParsedErrors;
import com.urbanmove.incidents.infrastructure.in.http.parsing.ParsedValue;
import io.javalin.http.Context;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.DoubleFunction;
import java.util.function.Function;
import java.util.stream.Stream;

/** Petición de alguien ya autenticado, con sus datos sin validar todavía. */
record RequestParser(Context ctx) {

    static final String CALLER = Caller.class.getName();

    Caller caller() {
        return ctx.attribute(CALLER);
    }

    UUID correlationId() {
        return CorrelationFilter.correlationIdOf(ctx.req());
    }

    Parsed<UUID> idempotencyKey() {
        String name = "Idempotency-Key";
        return new Parameter(name, Collections.list(ctx.req().getHeaders(name)))
                .required(CanonicalUuid::parse)
                .then(key -> new ParsedValue<>(key.value()));
    }

    Parsed<IncidentId> incidentId() {
        String name = "incidentId";
        return new Parameter(name, List.of(ctx.pathParam(name))).required(IncidentId::parse);
    }

    Parsed<JsonFields> body() {
        return JsonFields.read(ctx.bodyAsBytes());
    }

    QueryParser query() {
        return new QueryParser(ctx.queryParamMap());
    }

    /** Objeto JSON enviado por el cliente; `name` es el que lleva en los errores. */
    record JsonFields(String name, JsonNode node) {

        private static final ObjectReader STRICT = JsonMapper.builder()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .build()
                .reader();
        private static final String BODY = "body";

        static Parsed<JsonFields> read(byte[] body) {
            try {
                return of(BODY, STRICT.readTree(body));
            } catch (IOException malformed) {
                return Parsed.invalid(BODY, "must be one valid JSON object without repeated fields");
            }
        }

        static Parsed<JsonFields> of(String name, JsonNode node) {
            return node.isObject()
                    ? new ParsedValue<>(new JsonFields(name, node))
                    : Parsed.invalid(name, "must be a JSON object");
        }

        Parsed<JsonFields> onlyWith(String... accepted) {
            Iterator<String> sent = node.fieldNames();
            while (sent.hasNext()) {
                if (!List.of(accepted).contains(sent.next())) {
                    return Parsed.invalid(name, "only accepts " + String.join(", ", accepted));
                }
            }
            return new ParsedValue<>(this);
        }

        /** Un surrogate suelto no es texto Unicode y se guardaría cambiado. */
        <T> Parsed<T> text(String field, Function<String, ParseResult<T>> parser) {
            JsonNode value = node.path(field);
            if (value.isMissingNode()) {
                return Parsed.invalid(field, "is required");
            }
            if (!value.isTextual()) {
                return Parsed.invalid(field, "must be a string");
            }
            return StandardCharsets.UTF_8.newEncoder().canEncode(value.textValue())
                    ? Parsed.of(field, parser.apply(value.textValue()))
                    : Parsed.invalid(field, "must be valid Unicode text");
        }

        /** Lee un objeto cuyo único campo es `field`. */
        <T> Parsed<T> onlyText(String field, Function<String, ParseResult<T>> parser) {
            Parsed<JsonFields> known = onlyWith(field);
            Parsed<T> value = text(field, parser);
            return known.errors().isEmpty() ? value : new ParsedErrors<>(Parsed.errorsOf(known, value));
        }
    }

    /** Cabecera, parámetro de ruta o de query, con todos los valores que llegaron. */
    record Parameter(String name, List<String> values) {

        <T> Parsed<T> required(Function<String, ParseResult<T>> parser) {
            return values.isEmpty() ? Parsed.invalid(name, "is required") : single(parser);
        }

        <T> Parsed<Optional<T>> optional(Function<String, ParseResult<T>> parser) {
            return values.isEmpty()
                    ? new ParsedValue<>(Optional.empty())
                    : single(raw -> parser.apply(raw).map(Optional::of));
        }

        private <T> Parsed<T> single(Function<String, ParseResult<T>> parser) {
            return values.size() == 1
                    ? Parsed.of(name, parser.apply(values.getFirst()))
                    : Parsed.invalid(name, "must appear only once");
        }
    }

    /** Valores que el contrato admite, por su nombre publicado. */
    record NamedValues<T>(Map<String, T> byName) {

        static NamedValues<IncidentType> incidentTypes() {
            Stream<IncidentType> types = Stream.concat(
                    Stream.of(WithOrder.values()), Stream.of(WithoutOrder.values()));
            return of(types.toList(), IncidentType::name);
        }

        static NamedValues<IncidentFilter.State> incidentStates() {
            return of(List.of(IncidentFilter.State.values()), Enum::name);
        }

        private static <T> NamedValues<T> of(List<T> values, Function<T, String> nameOf) {
            Map<String, T> byName = new LinkedHashMap<>();
            for (T value : values) {
                byName.put(nameOf.apply(value), value);
            }
            return new NamedValues<>(byName);
        }

        ParseResult<T> parse(String name) {
            return byName.containsKey(name)
                    ? new Valid<>(byName.get(name))
                    : new Invalid<>("must be one of " + String.join(", ", byName.keySet()));
        }
    }

    /** Cuerpo de `POST /incidents`. */
    record ReportBody(
            VehicleId vehicleId, IncidentType type, IncidentDescription description, Optional<Location> location) {

        private static final String LOCATION = "location";

        static Parsed<ReportBody> parse(JsonFields body) {
            Parsed<JsonFields> known = body.onlyWith("vehicleId", "type", "description", LOCATION);
            Parsed<VehicleId> vehicleId = body.text("vehicleId", VehicleId::parse);
            Parsed<IncidentType> type = body.text("type", NamedValues.incidentTypes()::parse);
            Parsed<IncidentDescription> description = body.text("description", IncidentDescription::parse);
            Parsed<Optional<Location>> location = parseLocation(body);
            if (known instanceof ParsedValue<JsonFields>
                    && vehicleId instanceof ParsedValue<VehicleId>(var validId)
                    && type instanceof ParsedValue<IncidentType>(var validType)
                    && description instanceof ParsedValue<IncidentDescription>(var validDescription)
                    && location instanceof ParsedValue<Optional<Location>>(var validLocation)) {
                return new ParsedValue<>(new ReportBody(validId, validType, validDescription, validLocation));
            }
            return new ParsedErrors<>(Parsed.errorsOf(known, vehicleId, type, description, location));
        }

        /** Puede faltar, pero si está debe ser un objeto con sus dos coordenadas. */
        private static Parsed<Optional<Location>> parseLocation(JsonFields report) {
            JsonNode sent = report.node().path(LOCATION);
            return sent.isMissingNode()
                    ? new ParsedValue<>(Optional.empty())
                    : JsonFields.of(LOCATION, sent).then(ReportBody::parseCoordinates);
        }

        /** Comprueba cada coordenada por separado para informar de las dos a la vez. */
        private static Parsed<Optional<Location>> parseCoordinates(JsonFields fields) {
            Parsed<JsonFields> known = fields.onlyWith("lat", "lon");
            Parsed<Location> lat = coordinate(fields, "lat", value -> Location.parse(value, 0));
            Parsed<Location> lon = coordinate(fields, "lon", value -> Location.parse(0, value));
            if (known instanceof ParsedValue<JsonFields>
                    && lat instanceof ParsedValue<Location>(var onMeridian)
                    && lon instanceof ParsedValue<Location>(var onEquator)) {
                return new ParsedValue<>(Optional.of(new Location(onMeridian.lat(), onEquator.lon())));
            }
            return new ParsedErrors<>(Parsed.errorsOf(known, lat, lon));
        }

        private static Parsed<Location> coordinate(
                JsonFields fields, String axis, DoubleFunction<ParseResult<Location>> parser) {
            String field = LOCATION + "." + axis;
            JsonNode value = fields.node().path(axis);
            if (value.isMissingNode()) {
                return Parsed.invalid(field, "is required");
            }
            return value.isNumber()
                    ? Parsed.of(field, parser.apply(value.doubleValue()))
                    : Parsed.invalid(field, "must be a number");
        }
    }
}
