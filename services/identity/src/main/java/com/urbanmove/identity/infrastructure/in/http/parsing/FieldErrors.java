package com.urbanmove.identity.infrastructure.in.http.parsing;

import com.urbanmove.identity.architecture.model.ParseResult;
import com.urbanmove.identity.infrastructure.in.http.answer.ApiProblem;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Errores de una petición, que se acumulan para responderlos todos juntos conforme a RFC 7807. */
final class FieldErrors {

    private final List<ApiProblem.FieldError> errors = new ArrayList<>();

    void add(String field, String message) {
        errors.add(new ApiProblem.FieldError(field, message));
    }

    /** Vacío, con el error ya anotado, si el valor no es válido. */
    <T> Optional<T> collect(ParseResult<T> result, String field) {
        return switch (result) {
            case ParseResult.Valid<T>(var valid) -> Optional.of(valid);
            case ParseResult.Invalid<T>(var reason) -> {
                add(field, reason);
                yield Optional.empty();
            }
        };
    }

    void throwIfAny() {
        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
    }
}
