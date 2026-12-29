package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.ParseResult;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.util.Base64;

/** Cursor opaco del listado: la posición de la última incidencia devuelta. */
record ListCursor(SortKey position) {

    String encode() {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(position.text().getBytes(StandardCharsets.UTF_8));
    }

    /** Solo acepta el texto exacto que produce `encode`. */
    static ParseResult<ListCursor> decode(String raw) {
        try {
            byte[] text = Base64.getUrlDecoder().decode(raw);
            ListCursor cursor = new ListCursor(SortKey.parse(new String(text, StandardCharsets.UTF_8)));
            return cursor.encode().equals(raw)
                    ? new ParseResult.Valid<>(cursor)
                    : new ParseResult.Invalid<>("cursor is not in canonical form");
        } catch (IllegalArgumentException | DateTimeException malformed) {
            return new ParseResult.Invalid<>("malformed cursor: " + malformed.getMessage());
        }
    }
}
