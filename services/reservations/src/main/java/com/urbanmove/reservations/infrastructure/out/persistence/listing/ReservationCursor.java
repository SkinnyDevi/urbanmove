package com.urbanmove.reservations.infrastructure.out.persistence.listing;

import com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable;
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
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            return base64Url(raw).equals(cursor) ? parse(raw) : Optional.empty();
        } catch (IllegalArgumentException | DateTimeParseException _) {
            return Optional.empty();
        }
    }

    private static Optional<Token> parse(String raw) {
        if (raw.startsWith(DAY_PREFIX)) {
            return parseDay(raw.substring(DAY_PREFIX.length()));
        }
        if (raw.startsWith(GSI1_PREFIX)) {
            String gsi1sk = raw.substring(GSI1_PREFIX.length());
            return parseSortKey(gsi1sk).map(parts -> new ActiveSortKey(gsi1sk, parts.reservationId()));
        }
        return parseSortKey(raw)
                .map(parts -> new SortKey(raw, parts.instant().atZone(ZoneOffset.UTC).toLocalDate()));
    }

    private static Optional<Token> parseDay(String day) {
        if (!DAY_PATTERN.matcher(day).matches()) {
            return Optional.empty();
        }
        LocalDate parsed = LocalDate.parse(day);
        return parsed.toString().equals(day) ? Optional.of(new DayBoundary(parsed)) : Optional.empty();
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
        } catch (DateTimeParseException _) {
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
