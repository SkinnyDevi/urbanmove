package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentReport;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

/** Posición en un índice: instante en ms e incidencia, con el mismo orden como texto que en DynamoDB. */
record SortKey(Instant instant, IncidentId incidentId) implements Comparable<SortKey> {

    private static final DateTimeFormatter FIXED_UTC =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);
    private static final char SEPARATOR = '#';
    private static final char AFTER_SEPARATOR = SEPARATOR + 1;
    private static final int MAX_LENGTH = 1024;

    SortKey {
        instant = instant.truncatedTo(ChronoUnit.MILLIS);
        if (textOf(instant, incidentId).length() > MAX_LENGTH) {
            throw new IllegalArgumentException("sort key must not exceed " + MAX_LENGTH + " bytes");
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
}
