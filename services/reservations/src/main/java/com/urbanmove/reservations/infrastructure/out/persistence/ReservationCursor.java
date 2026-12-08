package com.urbanmove.reservations.infrastructure.out.persistence;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;

/** Codificación y validación estricta de cursores Base64URL para la paginación de reservas. */
final class ReservationCursor {

    private static final Pattern SORT_KEY_PATTERN =
            Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z#res-[a-z0-9-]+$");

    private ReservationCursor() {
    }

    static String encode(String sortKey) {
        if (sortKey == null || !SORT_KEY_PATTERN.matcher(sortKey).matches()) {
            throw new IllegalArgumentException("Invalid sort key for reservation cursor");
        }
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(sortKey.getBytes(StandardCharsets.UTF_8));
    }

    static Optional<String> tryDecode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return Optional.empty();
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(cursor);
            String sortKey = new String(decoded, StandardCharsets.UTF_8);
            if (SORT_KEY_PATTERN.matcher(sortKey).matches() && encode(sortKey).equals(cursor)) {
                return Optional.of(sortKey);
            }
        } catch (IllegalArgumentException ignored) {
            // Cursor mal formado.
        }
        return Optional.empty();
    }
}
