package com.urbanmove.incidents.infrastructure.out.persistence;

import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import com.urbanmove.incidents.infrastructure.out.persistence.SortKey.ListCursor;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Orden de las posiciones de un índice y cursor del listado, que solo acepta el texto exacto que él emite. */
class SortKeyTest {

    private static final ListCursor CURSOR = new ListCursor(new SortKey(T0.plusMillis(7), INCIDENT_ID));

    @Test
    void anIssuedCursorIsDecodedToTheSamePosition() {
        assertEquals(new Valid<>(CURSOR), ListCursor.decode(CURSOR.encode()));
        assertTrue(CURSOR.encode().matches("[A-Za-z0-9_-]+"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "inc-0089",
        "2026-11-15T10:30:00.007Z",
        "#inc-0089",
        "2026-11-15T10:30:00.007Z#",
        "2026-11-15T10:30:00.007Z#veh-0042",
        "2026-11-15T10:30:00.007Z#INC-0089",
        "2026-11-15T10:30:00.007Z#inc-0089#",
        "2026-11-15T10:30:00Z#inc-0089",
        "2026-11-15T10:30:00.0071Z#inc-0089",
        "2026-11-15t10:30:00.007z#inc-0089",
        "2026-13-15T10:30:00.007Z#inc-0089",
        "+12026-11-15T10:30:00.007Z#veh-0042"
    })
    void anEncodedTextThatIsNotAPositionIsInvalid(String text) {
        assertInvalid(encode(text));
    }

    /** Con dos bytes en el último grupo, el último carácter tiene dos bits sin usar que deben ser cero. */
    @Test
    void anotherEncodingOfTheSamePositionIsInvalid() {
        String cursor = new ListCursor(new SortKey(T0, new IncidentId("inc-123"))).encode();
        assertEquals(3, cursor.length() % 4);
        char last = cursor.charAt(cursor.length() - 1);
        String unusedBitsSet = cursor.substring(0, cursor.length() - 1) + (char) (last + 1);
        assertArrayEquals(Base64.getUrlDecoder().decode(cursor), Base64.getUrlDecoder().decode(unusedBitsSet));
        assertInvalid(unusedBitsSet);
        assertInvalid(cursor + "=");
        assertInvalid(" " + cursor);
    }

    @Test
    void aPositionLongerThanADynamoKeyIsInvalid() {
        assertInvalid(encode("2026-11-15T10:30:00.007Z#inc-" + "a".repeat(1024)));
    }

    @Test
    void positionsAreOrderedAsTheirText() {
        SortKey first = new SortKey(T0, new IncidentId("inc-2"));
        SortKey second = new SortKey(T0.plusNanos(999_999), new IncidentId("inc-3"));
        SortKey third = new SortKey(T0.plusMillis(1), new IncidentId("inc-1"));
        assertTrue(first.compareTo(second) < 0 && second.compareTo(third) < 0);
        assertTrue(first.text().compareTo(second.text()) < 0 && second.text().compareTo(third.text()) < 0);
    }

    @Test
    void theBoundOfAnInstantIncludesItsWholeMillisecond() {
        Instant now = T0.plusMillis(5).plusNanos(1);
        String bound = SortKey.boundAfter(now);
        assertTrue(new SortKey(T0.plusMillis(5), new IncidentId("inc-zzz")).text().compareTo(bound) < 0);
        assertTrue(new SortKey(T0.plusMillis(6), new IncidentId("inc-0")).text().compareTo(bound) > 0);
    }

    private static void assertInvalid(String cursor) {
        assertInstanceOf(Invalid.class, ListCursor.decode(cursor), cursor);
    }

    private static String encode(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
