package com.urbanmove.analyticsingestion.domain;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.UUID;

/** Construcción determinista de claves de partición S3 para raw/, trusted/ y curated/. */
public final class PartitionKey {
    private static final DateTimeFormatter FILE_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssSSS").withZone(ZoneOffset.UTC);

    private PartitionKey() {
    }

    public static String rawKey(Instant timestamp, String sourceService, String recordId) {
        Objects.requireNonNull(timestamp, "timestamp");
        requireText(sourceService, "sourceService");
        requireText(recordId, "recordId");
        ZonedDateTime utc = timestamp.atZone(ZoneOffset.UTC);
        return String.format("raw/year=%04d/month=%02d/day=%02d/source=%s/%s.jsonl",
                utc.getYear(), utc.getMonthValue(), utc.getDayOfMonth(), sourceService, recordId);
    }

    public static String trustedKey(String eventType, Instant timestamp, UUID eventId, Instant ingestedAt) {
        requireText(eventType, "eventType");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(ingestedAt, "ingestedAt");
        ZonedDateTime utc = timestamp.atZone(ZoneOffset.UTC);
        return String.format("trusted/event_type=%s/year=%04d/month=%02d/day=%02d/%s-%s.jsonl",
                eventType, utc.getYear(), utc.getMonthValue(), utc.getDayOfMonth(),
                FILE_TIMESTAMP.format(ingestedAt), eventId);
    }

    public static String curatedKey(AnalyticsDomain domain, Instant timestamp, UUID eventId, Instant ingestedAt) {
        Objects.requireNonNull(domain, "domain");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(ingestedAt, "ingestedAt");
        ZonedDateTime utc = timestamp.atZone(ZoneOffset.UTC);
        return String.format("curated/domain=%s/events/year=%04d/month=%02d/day=%02d/%s-%s.jsonl",
                domain.slug(), utc.getYear(), utc.getMonthValue(), utc.getDayOfMonth(),
                FILE_TIMESTAMP.format(ingestedAt), eventId);
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
