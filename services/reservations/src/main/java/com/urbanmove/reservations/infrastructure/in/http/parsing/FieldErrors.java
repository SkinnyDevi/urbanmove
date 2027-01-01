package com.urbanmove.reservations.infrastructure.in.http.parsing;

import com.urbanmove.reservations.architecture.model.ParseResult;
import com.urbanmove.reservations.infrastructure.in.http.answer.ApiProblem;
import java.util.ArrayList;
import java.util.List;

/** Errores de una petición, que se acumulan para responderlos todos juntos conforme a RFC 7807. */
final class FieldErrors {

    private final List<ApiProblem.FieldError> errors = new ArrayList<>();

    void add(String field, String message) {
        errors.add(new ApiProblem.FieldError(field, message));
    }

    /** Devuelve {@code null} y anota el error si el valor no es válido, para seguir acumulando el resto. */
    <T> T collect(ParseResult<T> result, String field) {
        return switch (result) {
            case ParseResult.Valid<T>(var valid) -> valid;
            case ParseResult.Invalid<T>(var reason) -> {
                add(field, reason);
                yield null;
            }
        };
    }

    void throwIfAny() {
        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
    }
}
