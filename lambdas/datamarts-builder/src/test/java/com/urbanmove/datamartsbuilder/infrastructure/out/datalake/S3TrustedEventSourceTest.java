package com.urbanmove.datamartsbuilder.infrastructure.out.datalake;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.ports.out.StorageUnavailableException;

import org.junit.jupiter.api.Test;

import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.paginators.ListObjectsV2Iterable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class S3TrustedEventSourceTest {

    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @Test
    void parseJsonlReadsTrustedAndCuratedEventsAndSkipsMalformedLines() throws IOException {
        String jsonl = String.join("\n",
                "",
                """
                {"eventId":"evt-1","timestamp":"2026-11-09T08:00:00.000Z","source":"urbanmove.reservations","eventType":"VehicleReserved","schemaVersion":"1.0.0","correlationId":"corr-1","ingestedAt":"2026-11-09T08:00:01.000Z","piiPseudonymized":true,"payload":{"vehicleId":"veh-001","reservationId":null}}""",
                "{not-valid-json",
                """
                {"eventId":"evt-2","timestamp":"2026-11-09T08:05:00.000Z","source":"urbanmove.rides","eventType":"RideStarted","schemaVersion":"1.0.0","correlationId":"corr-2","payload":{"vehicleId":"veh-001"}}""");

        S3TrustedEventSource source = new S3TrustedEventSource(noopS3(), "urbanmove-datalake", json);
        List<TrustedEvent> events = source.parseJsonl(
                new ByteArrayInputStream(jsonl.getBytes(StandardCharsets.UTF_8)),
                "trusted/test.jsonl");

        assertEquals(2, events.size());

        TrustedEvent first = events.get(0);
        assertEquals("evt-1", first.eventId());
        assertTrue(first.piiPseudonymized());
        assertEquals(Instant.parse("2026-11-09T08:00:01.000Z"), first.ingestedAt());
        assertTrue(first.payload().containsKey("reservationId"));
        assertNull(first.payload().get("reservationId"));

        TrustedEvent second = events.get(1);
        assertEquals("evt-2", second.eventId());
        assertFalse(second.piiPseudonymized());
        assertEquals(Instant.parse("2026-11-09T08:05:00.000Z"), second.ingestedAt());
    }

    @Test
    void readByPrefixListsAndStreamsSortedJsonlObjects() {
        Map<String, String> objects = Map.of(
                "trusted/b.jsonl",
                "{\"eventId\":\"evt-b\",\"timestamp\":\"2026-11-09T08:02:00.000Z\",\"source\":\"urbanmove.rides\",\"eventType\":\"RideStarted\",\"schemaVersion\":\"1.0.0\",\"correlationId\":\"corr-b\",\"payload\":{}}\n",
                "trusted/a.jsonl",
                "{\"eventId\":\"evt-a\",\"timestamp\":\"2026-11-09T08:01:00.000Z\",\"source\":\"urbanmove.reservations\",\"eventType\":\"VehicleReserved\",\"schemaVersion\":\"1.0.0\",\"correlationId\":\"corr-a\",\"payload\":{}}\n",
                "trusted/ignore.txt",
                "ignored");

        List<String> requestedKeys = new ArrayList<>();
        S3Client s3 = stubS3(objects, requestedKeys, false);
        S3TrustedEventSource source = new S3TrustedEventSource(s3, "urbanmove-datalake", json);

        List<TrustedEvent> loaded = source.readByPrefix("trusted/");

        assertEquals(List.of("trusted/a.jsonl", "trusted/b.jsonl"), requestedKeys);
        assertEquals(List.of("evt-a", "evt-b"), loaded.stream().map(TrustedEvent::eventId).toList());
    }

    @Test
    void wrapsSdkFailuresInStorageUnavailableException() {
        S3Client failingS3 = stubS3(Map.of(), new ArrayList<>(), true);
        S3TrustedEventSource source = new S3TrustedEventSource(failingS3, "urbanmove-datalake", json);

        assertThrows(StorageUnavailableException.class, () -> source.readByPrefix("trusted/"));
        assertThrows(StorageUnavailableException.class, () -> source.readByKeys(List.of("trusted/a.jsonl")));
    }

    private static S3Client noopS3() {
        return stubS3(Map.of(), new ArrayList<>(), false);
    }

    private static S3Client stubS3(
            Map<String, String> objects, List<String> requestedKeys, boolean fail) {
        return (S3Client) Proxy.newProxyInstance(
                S3Client.class.getClassLoader(),
                new Class<?>[]{S3Client.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "listObjectsV2Paginator" -> new ListObjectsV2Iterable(
                            (S3Client) proxy, (ListObjectsV2Request) args[0]);
                    case "listObjectsV2" -> {
                        if (fail) {
                            throw SdkClientException.create("S3 unavailable");
                        }
                        List<S3Object> s3Objects = objects.keySet().stream()
                                .map(k -> S3Object.builder().key(k).build())
                                .toList();
                        yield ListObjectsV2Response.builder()
                                .contents(s3Objects)
                                .isTruncated(false)
                                .build();
                    }
                    case "getObject" -> {
                        if (fail) {
                            throw SdkClientException.create("S3 unavailable");
                        }
                        GetObjectRequest req = (GetObjectRequest) args[0];
                        requestedKeys.add(req.key());
                        byte[] bytes = objects.getOrDefault(req.key(), "").getBytes(StandardCharsets.UTF_8);
                        yield new ResponseInputStream<>(
                                GetObjectResponse.builder().build(),
                                AbortableInputStream.create(new ByteArrayInputStream(bytes)));
                    }
                    case "close" -> null;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
