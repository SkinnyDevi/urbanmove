package com.urbanmove.analyticsingestion.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** Particionado S3 para raw/, trusted/ y curated/ (AGENTS.md 7.1 y docs/datamarts/README.md). */
class PartitionKeyTest {
    private static final UUID EVENT_ID = UUID.fromString("2d3a9c74-3e2b-4b9c-9d73-2c8b3e4f5a03");

    @Test
    void buildsRawPartitionWithServiceAndRecordId() {
        Instant timestamp = Instant.parse("2026-11-15T09:00:00.000Z");

        String key = PartitionKey.rawKey(timestamp, "reservations", EVENT_ID.toString());

        assertEquals(
                "raw/year=2026/month=11/day=15/source=reservations/2d3a9c74-3e2b-4b9c-9d73-2c8b3e4f5a03.jsonl",
                key);
    }

    @Test
    void buildsRawPartitionWithUnknownSourceAndMessageIdFallback() {
        Instant ingestedAt = Instant.parse("2026-03-05T04:05:06.007Z");

        String key = PartitionKey.rawKey(ingestedAt, "unknown", "msg-42");

        assertEquals("raw/year=2026/month=03/day=05/source=unknown/msg-42.jsonl", key);
    }

    @Test
    void buildsTrustedPartitionWithEventTypeAndIngestedTimestampPrefix() {
        Instant eventTime = Instant.parse("2026-11-15T09:00:00.000Z");
        Instant ingestedAt = Instant.parse("2026-11-15T09:00:01.234Z");

        String key = PartitionKey.trustedKey("VehicleReserved", eventTime, EVENT_ID, ingestedAt);

        assertEquals(
                "trusted/event_type=VehicleReserved/year=2026/month=11/day=15/"
                        + "20261115T090001234-2d3a9c74-3e2b-4b9c-9d73-2c8b3e4f5a03.jsonl",
                key);
    }

    @Test
    void buildsCuratedPartitionUnderDomainEventsSubfolderWithZeroPaddedMonthAndDay() {
        Instant eventTime = Instant.parse("2026-03-05T14:22:10.000Z");
        Instant ingestedAt = Instant.parse("2026-03-05T14:22:11.009Z");

        String key = PartitionKey.curatedKey(AnalyticsDomain.RESERVATIONS, eventTime, EVENT_ID, ingestedAt);

        assertEquals(
                "curated/domain=reservations/events/year=2026/month=03/day=05/"
                        + "20260305T142211009-2d3a9c74-3e2b-4b9c-9d73-2c8b3e4f5a03.jsonl",
                key);
    }
}
