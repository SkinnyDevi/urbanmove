package com.urbanmove.history.integration;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import com.urbanmove.history.application.DuplicateEventException;
import com.urbanmove.history.application.port.HistoryPage;
import com.urbanmove.history.application.port.HistoryQuery;
import com.urbanmove.history.domain.HistoryEvent;
import com.urbanmove.history.domain.HistoryEventType;
import com.urbanmove.history.domain.UserId;
import com.urbanmove.history.domain.VehicleId;
import com.urbanmove.history.domain.ZoneId;
import com.urbanmove.history.domain.ZoneRef;
import com.urbanmove.history.infrastructure.ServiceConfig;
import com.urbanmove.history.infrastructure.aws.AwsClients;
import com.urbanmove.history.infrastructure.dynamo.DynamoHistoryRepository;
import com.urbanmove.history.infrastructure.dynamo.HistoryTable;

/** Pruebas directas del repositorio DynamoDB (HistoryTable + DynamoHistoryRepository) en LocalStack 4.14.0. */
class DynamoHistoryRepositoryTest {
    private static final String TABLE = "urbanmove-history";

    private static final GenericContainer<?> LOCALSTACK = new GenericContainer<>("localstack/localstack:4.14.0")
            .withEnv("SERVICES", "dynamodb")
            .withExposedPorts(4566)
            .waitingFor(Wait.forLogMessage(".*Ready\\.\\n", 1).withStartupTimeout(Duration.ofMinutes(2)));

    private static DynamoDbClient dynamo;
    private static DynamoHistoryRepository repository;

    @BeforeAll
    static void startDynamo() {
        LOCALSTACK.start();
        URI endpoint = URI.create("http://" + LOCALSTACK.getHost() + ":" + LOCALSTACK.getMappedPort(4566));
        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");

        ServiceConfig config = new ServiceConfig("history-test", 0, "us-east-1", endpoint.toString(),
                TABLE, true, "http://localhost:4566/000000000000/history-queue", 1,
                "test-only-secret-with-at-least-32-bytes!!");
        SdkHttpClient http = AwsClients.httpClient();
        dynamo = DynamoDbClient.builder()
                .endpointOverride(endpoint)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
                .region(Region.of(config.awsRegion()))
                .httpClient(http)
                .build();

        HistoryTable.createIfMissing(dynamo, TABLE);
        // Verificar idempotencia de createIfMissing
        assertDoesNotThrow(() -> HistoryTable.createIfMissing(dynamo, TABLE));

        repository = new DynamoHistoryRepository(dynamo, TABLE);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            dynamo.close();
            http.close();
        }));
    }

    private static VehicleId newVeh() {
        return new VehicleId("veh-ddb-" + UUID.randomUUID().toString().substring(0, 8));
    }

    private static UserId newUsr() {
        return new UserId("usr-ddb-" + UUID.randomUUID().toString().substring(0, 8));
    }

    private static HistoryEvent event(UUID eventId, Instant ts, HistoryEventType type, UUID corrId,
                                      VehicleId vehId, List<VehicleId> indexed, UserId usrId, ZoneRef zone) {
        return new HistoryEvent(
                eventId,
                ts,
                "urbanmove.test",
                type,
                "1.0.0",
                corrId,
                vehId,
                indexed,
                usrId,
                zone,
                ts.plusSeconds(1),
                "{\"ok\":true}");
    }

    @Test
    void recordsEventAtomicallyAndRejectsDuplicateEventId() {
        UUID eventId = UUID.randomUUID();
        UUID corrId = UUID.randomUUID();
        VehicleId veh = newVeh();
        UserId usr = newUsr();
        HistoryEvent item = event(eventId, Instant.parse("2026-11-10T10:00:00.000Z"),
                HistoryEventType.VehicleReserved, corrId, veh, List.of(veh), usr, new ZoneId("tafira"));

        assertFalse(repository.isProcessed(eventId));
        repository.record(item);
        assertTrue(repository.isProcessed(eventId));

        DuplicateEventException dup = assertThrows(DuplicateEventException.class, () -> repository.record(item));
        assertEquals(eventId, dup.eventId());

        assertEquals(1, repository.search(new HistoryQuery(null, null, null, null, corrId, null, null, 50, null)).items().size());
        assertEquals(1, repository.searchByVehicle(veh, HistoryQuery.forTimeline(null, null, null, 50, null)).items().size());
        assertEquals(1, repository.searchByUser(usr, HistoryQuery.forTimeline(null, null, null, 50, null)).items().size());
    }

    @Test
    void projectsMultiVehicleRelocationOnceGloballyAndUnderEveryVehicle() {
        UUID eventId = UUID.randomUUID();
        UUID corrId = UUID.randomUUID();
        VehicleId v1 = newVeh();
        VehicleId v2 = newVeh();
        HistoryEvent relocation = event(eventId, Instant.parse("2026-11-11T10:00:00.000Z"),
                HistoryEventType.RelocationOrderCompleted, corrId, null, List.of(v1, v2), null, new ZoneId("triana"));

        repository.record(relocation);

        HistoryPage global = repository.search(new HistoryQuery(null, null, null, null, corrId, null, null, 50, null));
        assertEquals(1, global.items().size());
        assertNull(global.items().get(0).vehicleId());
        assertEquals(List.of(v1, v2), global.items().get(0).indexedVehicleIds());

        HistoryPage t1 = repository.searchByVehicle(v1, HistoryQuery.forTimeline(null, null, null, 50, null));
        HistoryPage t2 = repository.searchByVehicle(v2, HistoryQuery.forTimeline(null, null, null, 50, null));
        assertEquals(1, t1.items().size());
        assertEquals(1, t2.items().size());
        assertNull(t1.items().get(0).vehicleId());
        assertEquals(eventId, t1.items().get(0).eventId());
        assertEquals(eventId, t2.items().get(0).eventId());
    }

    @Test
    void vehicleRetiredOmitsZoneAttributeAndIsExcludedFromZoneGsi() {
        VehicleId veh = newVeh();
        UUID corrId = UUID.randomUUID();
        String uniqueZone = "zone-" + UUID.randomUUID().toString().substring(0, 6);
        HistoryEvent retired = event(UUID.randomUUID(), Instant.parse("2026-11-12T10:00:00.000Z"),
                HistoryEventType.VehicleRetired, corrId, veh, List.of(veh), null, ZoneRef.NONE);

        repository.record(retired);

        HistoryPage byCorr = repository.search(new HistoryQuery(null, null, null, null, corrId, null, null, 50, null));
        assertEquals(1, byCorr.items().size());
        assertSame(ZoneRef.NONE, byCorr.items().get(0).zoneRef());

        HistoryPage byZone = repository.search(new HistoryQuery(null, null, new ZoneId(uniqueZone), null, null, null, null, 50, null));
        assertTrue(byZone.items().isEmpty());

        HistoryPage byVehicleWithZone = repository.searchByVehicle(
                veh, new HistoryQuery(null, null, new ZoneId(uniqueZone), null, null, null, null, 50, null));
        assertTrue(byVehicleWithZone.items().isEmpty());

        HistoryPage byVehicle = repository.searchByVehicle(veh, HistoryQuery.forTimeline(null, null, null, 50, null));
        assertEquals(1, byVehicle.items().size());
        assertSame(ZoneRef.NONE, byVehicle.items().get(0).zoneRef());
    }

    @Test
    void routesQueriesAcrossAllFiltersAndInclusiveNanosecondTimeBounds() {
        VehicleId veh = newVeh();
        UserId usr = newUsr();
        UUID corr = UUID.randomUUID();
        ZoneId zoneA = new ZoneId("zona-" + UUID.randomUUID().toString().substring(0, 6));
        ZoneId zoneB = new ZoneId("zona-" + UUID.randomUUID().toString().substring(0, 6));

        Instant t1 = Instant.parse("2026-11-13T10:00:00.000000100Z");
        Instant t2 = Instant.parse("2026-11-13T10:00:00.000000200Z");
        Instant t3 = Instant.parse("2026-11-13T10:05:00.000000000Z");

        UUID e1 = UUID.randomUUID();
        UUID e2 = UUID.randomUUID();
        UUID e3 = UUID.randomUUID();

        repository.record(event(e1, t1, HistoryEventType.VehicleReserved, corr, veh, List.of(veh), usr, zoneA));
        repository.record(event(e2, t2, HistoryEventType.RideStarted, corr, veh, List.of(veh), usr, zoneA));
        repository.record(event(e3, t3, HistoryEventType.RideFinished, corr, veh, List.of(veh), usr, zoneB));

        // Por correlationId (GSI) con orden inverso
        assertEquals(List.of(e3, e2, e1),
                repository.search(new HistoryQuery(null, null, null, null, corr, null, null, 50, null))
                        .items().stream().map(HistoryEvent::eventId).toList());

        // Por zoneId (GSI) + eventType (FilterExpression)
        assertEquals(List.of(e2),
                repository.search(new HistoryQuery(null, null, zoneA, HistoryEventType.RideStarted, null, null, null, 50, null))
                        .items().stream().map(HistoryEvent::eventId).toList());

        // Por eventType (GSI) + ventana inclusiva exacta t1..t1
        assertEquals(List.of(e1),
                repository.search(new HistoryQuery(null, null, null, HistoryEventType.VehicleReserved, null, t1, t1, 50, null))
                        .items().stream().map(HistoryEvent::eventId).toList());

        // Por userId (tabla principal USER#) + filtros combinados
        assertEquals(List.of(e2),
                repository.search(new HistoryQuery(usr, null, zoneA, HistoryEventType.RideStarted, corr, t1, t2, 50, null))
                        .items().stream().map(HistoryEvent::eventId).toList());

        // Por vehicleId (tabla principal VEHICLE#) + filtros combinados
        assertEquals(List.of(e3),
                repository.search(new HistoryQuery(usr, veh, zoneB, HistoryEventType.RideFinished, corr, t2, t3, 50, null))
                        .items().stream().map(HistoryEvent::eventId).toList());
    }

    @Test
    void paginatesReverseChronologicallyAcrossMainTableAndGsiWithCursorValidation() {
        VehicleId veh = newVeh();
        UUID corr = UUID.randomUUID();
        ZoneId zone = new ZoneId("zona-" + UUID.randomUUID().toString().substring(0, 6));
        Instant base = Instant.parse("2026-11-14T08:00:00.000Z");

        List<UUID> expected = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            UUID id = UUID.randomUUID();
            expected.add(0, id);
            HistoryEventType type = i % 2 == 0 ? HistoryEventType.VehicleBatteryLow : HistoryEventType.VehicleReserved;
            repository.record(event(id, base.plusMillis(i * 50L), type, corr, veh, List.of(veh), null, zone));
        }

        // Paginación en tabla principal (VEHICLE#)
        List<UUID> fromVehicle = drainPages(cursor -> repository.searchByVehicle(
                veh, HistoryQuery.forTimeline(null, null, null, 2, cursor)));
        assertEquals(expected, fromVehicle);

        // Paginación en GSI (gsi_correlation) con FilterExpression (eventType = VehicleBatteryLow -> índices 4, 2, 0)
        List<UUID> expectedBattery = List.of(expected.get(0), expected.get(2), expected.get(4));
        List<UUID> fromGsiFiltered = drainPages(cursor -> repository.search(
                new HistoryQuery(null, null, null, HistoryEventType.VehicleBatteryLow, corr, null, null, 2, cursor)));
        assertEquals(expectedBattery, fromGsiFiltered);

        // Validación de cursores inválidos o manipulados
        assertThrows(IllegalArgumentException.class, () -> repository.search(
                new HistoryQuery(null, null, null, null, corr, null, null, 2, "not-valid!")));

        String wrongPartitionCursor = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("v1|VEHICLE#veh-other|2026-11-14T08:00:00.000000000Z#11111111-1111-4111-8111-111111111111"
                        .getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> repository.searchByVehicle(
                veh, HistoryQuery.forTimeline(null, null, null, 2, wrongPartitionCursor)));
    }

    @Test
    void existsForVehicleAndUserDistinguishesMissingFromExisting() {
        VehicleId missingVeh = newVeh();
        UserId missingUsr = newUsr();
        assertFalse(repository.existsForVehicle(missingVeh));
        assertFalse(repository.existsForUser(missingUsr));

        VehicleId veh = newVeh();
        UserId usr = newUsr();
        repository.record(event(UUID.randomUUID(), Instant.parse("2026-11-15T09:00:00.000Z"),
                HistoryEventType.RideStarted, UUID.randomUUID(), veh, List.of(veh), usr, new ZoneId("tafira")));

        assertTrue(repository.existsForVehicle(veh));
        assertTrue(repository.existsForUser(usr));
    }

    private static List<UUID> drainPages(java.util.function.Function<String, HistoryPage> fetcher) {
        List<UUID> ids = new ArrayList<>();
        String cursor = null;
        int guard = 0;
        do {
            HistoryPage page = fetcher.apply(cursor);
            page.items().forEach(item -> ids.add(item.eventId()));
            cursor = page.nextCursor();
            guard++;
        } while (cursor != null && guard < 20);
        assertNull(cursor, "Pagination did not terminate cleanly");
        return ids;
    }
}
