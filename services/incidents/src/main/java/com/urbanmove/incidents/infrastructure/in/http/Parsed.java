package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.ParseResult;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

/** Dato de la petición ya leído, o todos los errores que tiene. */
sealed interface Parsed<T> {

    /** Vacío si el dato es válido. */
    List<FieldError> errors();

    <R> Parsed<R> then(Function<T, Parsed<R>> next);

    static <T> Parsed<T> of(String field, ParseResult<T> result) {
        return switch (result) {
            case ParseResult.Valid<T>(var value) -> new Valid<>(value);
            case ParseResult.Invalid<T>(var reason) -> invalid(field, reason);
        };
    }

    static <T> Parsed<T> invalid(String field, String message) {
        return new Invalid<>(List.of(new FieldError(field, message)));
    }

    static List<FieldError> errorsOf(Parsed<?>... parts) {
        return Stream.of(parts).flatMap(part -> part.errors().stream()).toList();
    }

    /** Dato que cumple el contrato. */
    record Valid<T>(T value) implements Parsed<T> {

        @Override
        public List<FieldError> errors() {
            return List.of();
        }

        @Override
        public <R> Parsed<R> then(Function<T, Parsed<R>> next) {
            return next.apply(value);
        }
    }

    /** Dato que no lo cumple. */
    record Invalid<T>(List<FieldError> errors) implements Parsed<T> {

        @Override
        public <R> Parsed<R> then(Function<T, Parsed<R>> next) {
            return new Invalid<>(errors);
        }
    }

    /** Dato de la petición que no cumple el contrato, sin repetir lo que se envió. */
    record FieldError(String field, String message) {
    }
}
