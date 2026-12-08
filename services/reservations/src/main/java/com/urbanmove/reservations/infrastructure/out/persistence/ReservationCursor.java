package com.urbanmove.reservations.infrastructure.out.persistence;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Codificación y validación estricta de cursores Base64URL para la paginación de reservas. */
final class ReservationCursor {

    private static final String DAY_PREFIX = "DAY#";
    private static final String GSI1_PREFIX = "GSI1#";
    private static final Pattern SORT_KEY_PATTERN =
            Pattern.compile("^(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z)#(res-[a-z0-9-]+)$");
    private static final Pattern DAY_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");

    sealed interface Token permits SortKey, DayBoundary, ActiveSortKey {}

    record SortKey(String value, LocalDate utcDate) implements Token {}

    record DayBoundary(LocalDate nextDay) implements Token {}

    record ActiveSortKey(String value, String reservationId) implements Token {}

    private ReservationCursor() {
    }

    static String encodeSortKey(String sortKey) {
        parseSortKey(sortKey)
                .orElseThrow(() -> new IllegalArgumentException("Invalid sort key for reservation cursor"));
        return base64Url(sortKey);
    }

    static String encodeDayBoundary(LocalDate nextDay) {
        Objects.requireNonNull(nextDay, "nextDay");
        return base64Url(DAY_PREFIX + nextDay);
    }

    static String encodeActiveSortKey(String gsi1SortKey) {
        parseSortKey(gsi1SortKey)
                .orElseThrow(() -> new IllegalArgumentException("Invalid active sort key for reservation cursor"));
        return base64Url(GSI1_PREFIX + gsi1SortKey);
    }

    static Optional<Token> tryDecode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return Optional.empty();
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(cursor);
            String raw = new String(decoded, StandardCharsets.UTF_8);
            if (!base64Url(raw).equals(cursor)) {
                return Optional.empty();
            }
            if (raw.startsWith(DAY_PREFIX)) {
                String dateStr = raw.substring(DAY_PREFIX.length());
                if (!DAY_PATTERN.matcher(dateStr).matches()) {
                    return Optional.empty();
                }
                LocalDate parsed = LocalDate.parse(dateStr);
                return parsed.toString().equals(dateStr)
                        ? Optional.of(new DayBoundary(parsed))
                        : Optional.empty();
            }
            if (raw.startsWith(GSI1_PREFIX)) {
                String gsi1sk = raw.substring(GSI1_PREFIX.length());
                return parseSortKey(gsi1sk)
                        .map(parts -> new ActiveSortKey(gsi1sk, parts.reservationId()));
            }
            return parseSortKey(raw)
                    .map(parts -> new SortKey(raw, parts.instant().atZone(ZoneOffset.UTC).toLocalDate()));
        } catch (IllegalArgumentException | DateTimeParseException ignored) {
            return Optional.empty();
        }
    }

    private static Optional<ParsedSortKey> parseSortKey(String sortKey) {
        if (sortKey == null) {
            return Optional.empty();
        }
        Matcher matcher = SORT_KEY_PATTERN.matcher(sortKey);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        String ts = matcher.group(1);
        String reservationId = matcher.group(2);
        try {
            Instant instant = Instant.parse(ts);
            if (!ReservationsTable.timestamp(instant).equals(ts)) {
                return Optional.empty();
            }
            return Optional.of(new ParsedSortKey(instant, reservationId));
        } catch (DateTimeParseException ignored) {
            return Optional.empty();
        }
    }

    private static String base64Url(String raw) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private record ParsedSortKey(Instant instant, String reservationId) {}
}
