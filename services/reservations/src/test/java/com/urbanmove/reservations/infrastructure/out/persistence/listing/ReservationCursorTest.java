package com.urbanmove.reservations.infrastructure.out.persistence.listing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Tests unitarios de codificación y validación estricta de `ReservationCursor`. */
final class ReservationCursorTest {

    @Test
    void encodesAndDecodesValidSortKeyDayBoundaryAndActiveSortKey() {
        String sortKey = "2026-11-15T09:00:00.000Z#res-0123";
        String encodedSort = ReservationCursor.encodeSortKey(sortKey);
        assertEquals(
                Optional.of(new ReservationCursor.SortKey(sortKey, LocalDate.of(2026, 11, 15))),
                ReservationCursor.tryDecode(encodedSort));

        LocalDate day = LocalDate.of(2026, 11, 14);
        String encodedDay = ReservationCursor.encodeDayBoundary(day);
        assertEquals(
                Optional.of(new ReservationCursor.DayBoundary(day)),
                ReservationCursor.tryDecode(encodedDay));

        String gsi1sk = "2026-11-15T09:15:00.000Z#res-0456";
        String encodedActive = ReservationCursor.encodeActiveSortKey(gsi1sk);
        assertEquals(
                Optional.of(new ReservationCursor.ActiveSortKey(gsi1sk, "res-0456")),
                ReservationCursor.tryDecode(encodedActive));
    }

    @Test
    void rejectsMalformedOrNonCanonicalCursors() {
        assertTrue(ReservationCursor.tryDecode(null).isEmpty());
        assertTrue(ReservationCursor.tryDecode("   ").isEmpty());
        assertTrue(ReservationCursor.tryDecode("not-base64!!!").isEmpty());
        assertTrue(ReservationCursor.tryDecode(b64("invalid-key")).isEmpty());
        assertTrue(ReservationCursor.tryDecode(b64("DAY#2026-02-30")).isEmpty());
        assertTrue(ReservationCursor.tryDecode(b64("DAY#not-a-date")).isEmpty());
        assertTrue(ReservationCursor.tryDecode(b64("2026-02-30T09:00:00.000Z#res-1")).isEmpty());
        assertTrue(ReservationCursor.tryDecode(b64("GSI1#invalid")).isEmpty());
        // Base64 con padding '=' no canónico debe rechazarse
        String padded = Base64.getUrlEncoder()
                .encodeToString("2026-11-15T09:00:00.000Z#res-1".getBytes(StandardCharsets.UTF_8));
        if (padded.endsWith("=")) {
            assertTrue(ReservationCursor.tryDecode(padded).isEmpty());
        }
        assertThrows(IllegalArgumentException.class, () -> ReservationCursor.encodeSortKey("bad"));
        assertThrows(IllegalArgumentException.class, () -> ReservationCursor.encodeActiveSortKey("bad"));
    }

    private static String b64(String raw) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }
}
