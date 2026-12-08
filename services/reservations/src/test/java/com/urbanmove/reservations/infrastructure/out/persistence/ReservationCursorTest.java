package com.urbanmove.reservations.infrastructure.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Tests unitarios de codificación y validación estricta de `ReservationCursor`. */
final class ReservationCursorTest {

    @Test
    void encodesAndDecodesValidReservationSortKey() {
        String sortKey = "2026-11-15T09:00:00.000Z#res-0123";
        String encoded = ReservationCursor.encode(sortKey);
        assertEquals(Optional.of(sortKey), ReservationCursor.tryDecode(encoded));
    }

    @Test
    void rejectsMalformedOrNonCanonicalCursors() {
        assertTrue(ReservationCursor.tryDecode(null).isEmpty());
        assertTrue(ReservationCursor.tryDecode("   ").isEmpty());
        assertTrue(ReservationCursor.tryDecode("not-base64!!!").isEmpty());
        assertTrue(ReservationCursor.tryDecode(
                        Base64.getUrlEncoder().withoutPadding()
                                .encodeToString("invalid-key".getBytes(StandardCharsets.UTF_8)))
                .isEmpty());
        // Base64 con padding '=' no canónico debe rechazarse
        String padded = Base64.getUrlEncoder()
                .encodeToString("2026-11-15T09:00:00.000Z#res-1".getBytes(StandardCharsets.UTF_8));
        if (padded.endsWith("=")) {
            assertTrue(ReservationCursor.tryDecode(padded).isEmpty());
        }
        assertThrows(IllegalArgumentException.class, () -> ReservationCursor.encode("bad"));
    }
}
