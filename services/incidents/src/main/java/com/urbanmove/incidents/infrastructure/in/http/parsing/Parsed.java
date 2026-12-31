package com.urbanmove.incidents.infrastructure.in.http.parsing;

import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.ParseResult;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

/** Dato de la petición ya leído, o todos los errores que tiene. */
public sealed interface Parsed<T>
        permits ParsedValue, ParsedErrors {

    /** Vacío si el dato es válido. */
    List<FieldError> errors();

    <R> Parsed<R> then(Function<T, Parsed<R>> next);

    static <T> Parsed<T> of(String field, ParseResult<T> result) {
        return switch (result) {
            case Valid<T>(var value) -> new ParsedValue<>(value);
            case Invalid<T>(var reason) -> invalid(field, reason);
        };
    }

    static <T> Parsed<T> invalid(String field, String message) {
        return new ParsedErrors<>(List.of(new FieldError(field, message)));
    }

    static List<FieldError> errorsOf(Parsed<?>... parts) {
        return Stream.of(parts).flatMap(part -> part.errors().stream()).toList();
    }

    /** Dato de la petición que no cumple el contrato, sin repetir lo que se envió. */
    record FieldError(String field, String message) {}
}
