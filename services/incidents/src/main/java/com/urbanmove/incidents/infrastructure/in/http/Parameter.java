package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.ParseResult;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/** Cabecera, parámetro de ruta o de query, con todos los valores que llegaron. */
record Parameter(String name, List<String> values) {

    <T> Parsed<T> required(Function<String, ParseResult<T>> parser) {
        return values.isEmpty() ? Parsed.invalid(name, "is required") : single(parser);
    }

    <T> Parsed<Optional<T>> optional(Function<String, ParseResult<T>> parser) {
        return values.isEmpty()
                ? new Parsed.Valid<>(Optional.empty())
                : single(raw -> parser.apply(raw).map(Optional::of));
    }

    private <T> Parsed<T> single(Function<String, ParseResult<T>> parser) {
        return values.size() == 1
                ? Parsed.of(name, parser.apply(values.getFirst()))
                : Parsed.invalid(name, "must appear only once");
    }
}
