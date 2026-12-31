package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.ParseResult;
import com.urbanmove.incidents.architecture.model.parse.Valid;

/** Longitud de un texto obligatorio, medida en code points como en JSON Schema. */
record TextLimit(int maxCodePoints) {

    ParseResult<String> validate(String raw) {
        if (raw == null || raw.isEmpty() || raw.codePointCount(0, raw.length()) > maxCodePoints) {
            return new Invalid<>("length must be between 1 and " + maxCodePoints);
        }
        return new Valid<>(raw);
    }
}
