package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.ParseResult;
import java.util.Optional;

/** Página pedida: tamaño y cursor opaco de la anterior. */
public record PageRequest(Limit limit, Optional<String> cursor) {

    /** Tamaño de página admitido por el contrato (1..200). */
    public record Limit(int value) {

        private static final int MAX = 200;

        public Limit {
            validate(value).orThrow("limit");
        }

        public static ParseResult<Limit> parse(int raw) {
            return validate(raw).map(Limit::new);
        }

        private static ParseResult<Integer> validate(int raw) {
            if (raw < 1 || raw > MAX) {
                return new ParseResult.Invalid<>("must be between 1 and " + MAX);
            }
            return new ParseResult.Valid<>(raw);
        }
    }
}
