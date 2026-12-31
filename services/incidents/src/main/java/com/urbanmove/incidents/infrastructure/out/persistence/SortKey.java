package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.IncidentReport;
import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.ParseResult;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import com.urbanmove.incidents.infrastructure.out.persistence.ItemKey.KeyLimit;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Base64;

/** Posición en un índice: instante en ms e incidencia, con el mismo orden como texto que en DynamoDB. */
record SortKey(Instant instant, IncidentId incidentId) implements Comparable<SortKey> {

    private static final DateTimeFormatter FIXED_UTC =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);
    private static final char SEPARATOR = '#';
    private static final char AFTER_SEPARATOR = SEPARATOR + 1;

    SortKey {
        instant = instant.truncatedTo(ChronoUnit.MILLIS);
        if (!KeyLimit.SORT.admits(textOf(instant, incidentId))) {
            throw new IllegalArgumentException("sort key is too long");
        }
    }

    static SortKey of(IncidentReport report) {
        return new SortKey(report.reportedAt(), report.incidentId());
    }

    static SortKey parse(String text) {
        int separator = text.indexOf(SEPARATOR);
        if (separator < 0) {
            throw new IllegalArgumentException("sort key must contain " + SEPARATOR);
        }
        return new SortKey(
                Instant.parse(text.substring(0, separator)), new IncidentId(text.substring(separator + 1)));
    }

    /** Texto mayor que toda posición hasta el milisegundo de `instant`, incluido, y menor que las siguientes. */
    static String boundAfter(Instant instant) {
        return FIXED_UTC.format(instant) + AFTER_SEPARATOR;
    }

    String text() {
        return textOf(instant, incidentId);
    }

    @Override
    public int compareTo(SortKey other) {
        return text().compareTo(other.text());
    }

    private static String textOf(Instant instant, IncidentId incidentId) {
        return FIXED_UTC.format(instant) + SEPARATOR + incidentId.value();
    }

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
                        ? new Valid<>(cursor)
                        : new Invalid<>("cursor is not in canonical form");
            } catch (IllegalArgumentException | DateTimeException malformed) {
                return new Invalid<>("malformed cursor: " + malformed.getMessage());
            }
        }
    }
}
