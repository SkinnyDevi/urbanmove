package com.urbanmove.datamartsbuilder.infrastructure.out.datalake;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;

import com.urbanmove.datamartsbuilder.architecture.model.common.EventEnvelope;
import com.urbanmove.datamartsbuilder.architecture.model.common.MaintenanceWork;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.RelocationStrategy;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserRole;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneRef;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.SummarySnapshot;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;
import com.urbanmove.datamartsbuilder.architecture.model.state.RelocationOrderRecord;
import com.urbanmove.datamartsbuilder.architecture.model.state.ReservationRecord;
import com.urbanmove.datamartsbuilder.architecture.model.state.UserRoleState;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleTracker;
import com.urbanmove.datamartsbuilder.architecture.ports.in.build.BuildDataMarts;
import com.urbanmove.datamartsbuilder.architecture.ports.out.Lookup;
import com.urbanmove.datamartsbuilder.architecture.ports.out.datalake.TrustedEventSource;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.AnalyticsMartStore;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.BuilderStateStore;
import com.urbanmove.datamartsbuilder.architecture.usecases.build.BuildDataMartsUseCase;

import org.junit.jupiter.api.Test;

import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CuratedMartSchemaContractTest {

    private static final String SCHEMA_HOST = "urbanmove.local";
    private static final String BASE_IRI = "https://" + SCHEMA_HOST + "/datamarts/schemas/";
    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00.000Z");

    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final SchemaRegistry registry = SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12,
            builder -> builder
                    .schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build())
                    .resourceLoaders(loaders -> loaders.resources(CuratedMartSchemaContractTest::readResource)));

    @Test
    void allSevenMartsValidateAgainstDraft202012JsonSchemasAndWriteExpectedS3Keys() throws IOException {
        Map<String, String> writtenObjects = new LinkedHashMap<>();
        S3CuratedMartWriter writer = new S3CuratedMartWriter(stubS3(writtenObjects), "urbanmove-datalake", json);

        DemandMart demandByType = new DemandMart(
                DemandMart.DemandGrain.ZONE_HOUR_TYPE,
                NOW,
                DemandMart.DemandThresholds.DEFAULT,
                List.of(new DemandMart.DemandSlot(
                        Instant.parse("2026-11-09T08:00:00.000Z"),
                        Instant.parse("2026-11-09T09:00:00.000Z"),
                        new ZoneId("las-canteras"),
                        VehicleType.BIKE,
                        2, 12, 10, 2, true,
                        DemandMart.BalanceStatus.DEFICIT, 1, 0)));
        DemandMart demandRollup = new DemandMart(
                DemandMart.DemandGrain.ZONE_HOUR,
                NOW,
                DemandMart.DemandThresholds.DEFAULT,
                List.of(new DemandMart.DemandSlot(
                        Instant.parse("2026-11-09T08:00:00.000Z"),
                        Instant.parse("2026-11-09T09:00:00.000Z"),
                        new ZoneId("las-canteras"),
                        null,
                        7, 3, 2, 1, false,
                        DemandMart.BalanceStatus.SURPLUS, 0, 1)));

        FleetMart fleetMart = new FleetMart(
                NOW, NOW,
                List.of(
                        new FleetMart.FleetStateBreakdown(
                                new ZoneId("las-canteras"), VehicleType.BIKE,
                                5, 1, 2, 1, 1, 0, 0, 0, 1, 11, 10),
                        new FleetMart.FleetStateBreakdown(
                                ZoneRef.NONE, VehicleType.SCOOTER,
                                0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 0)));

        MaintenanceMart maintenanceMart = new MaintenanceMart(
                new PeriodKey(PeriodType.DAY, "2026-11-09"), NOW,
                List.of(new MaintenanceMart.MaintenanceMetrics(
                        new ZoneId("las-canteras"), VehicleType.BIKE,
                        2, 1, 1,
                        new MaintenanceMart.WithdrawalsByReason(1, 0, 0, 0, 0),
                        1,
                        new MaintenanceMart.CompletedByWork(1, 0, 0),
                        7200L, 7200.0, 2.0)));

        OperationsMart operationsMart = new OperationsMart(
                new PeriodKey(PeriodType.DAY, "2026-11-09"), NOW,
                List.of(new OperationsMart.OperationsMetrics(
                        new ZoneId("triana"), new ZoneId("las-canteras"),
                        VehicleType.BIKE, RelocationStrategy.THRESHOLD_RULE,
                        2, 1, 1, 0.5, 4, 2, 1800L, 1800.0, 0L, 0.0, 1, 1.0)));

        RidesMart ridesMart = new RidesMart(
                new PeriodKey(PeriodType.DAY, "2026-11-09"), NOW,
                List.of(new RidesMart.RideMetrics(
                        new ZoneId("triana"), new ZoneId("las-canteras"),
                        VehicleType.SCOOTER, "06-10",
                        2, 1200L, 600.0, 10.0, null, null, 6.5, 3.25)));

        ReservationsMart reservationsMart = new ReservationsMart(
                new PeriodKey(PeriodType.DAY, "2026-11-09"), NOW,
                List.of(new ReservationsMart.ReservationMetrics(
                        new ZoneId("triana"), VehicleType.BIKE,
                        2, 0, 1, 1, 2, 0.5, 0.5, 1.0, 0.0, null)));

        UsersMart usersMart = new UsersMart(
                new PeriodKey(PeriodType.DAY, "2026-11-09"), NOW,
                new UsersMart.UsersSummary(1, 0, 0, 0, 0),
                List.of(new UsersMart.UserMetrics(
                        new UserId("usr-001"), UserRole.USER,
                        0, 0, 0, 0, 0L, 0.0, 0.0, false, null)));

        writer.writeDemand(demandByType);
        writer.writeDemand(demandRollup);
        writer.writeFleet(fleetMart);
        writer.writeMaintenance(maintenanceMart);
        writer.writeOperations(operationsMart);
        writer.writeRides(ridesMart);
        writer.writeReservations(reservationsMart);
        writer.writeUsers(usersMart);

        validate("dm_demand.schema.json", writtenObjects.get("curated/domain=demand/latest.json"));
        validate("dm_demand.schema.json", writtenObjects.get("curated/domain=demand/latest_zone_hour.json"));
        validate("dm_fleet.schema.json", writtenObjects.get("curated/domain=fleet/latest.json"));
        validate("dm_maintenance.schema.json", writtenObjects.get("curated/domain=maintenance/latest.json"));
        validate("dm_operations.schema.json", writtenObjects.get("curated/domain=operations/latest.json"));
        validate("dm_rides.schema.json", writtenObjects.get("curated/domain=rides/latest.json"));
        validate("dm_reservations.schema.json", writtenObjects.get("curated/domain=reservations/latest.json"));
        validate("dm_users.schema.json", writtenObjects.get("curated/domain=users/latest.json"));

        assertTrue(writtenObjects.containsKey("curated/domain=demand/year=2026/month=11/day=09/dm_demand.json"));
        assertTrue(writtenObjects.containsKey("curated/domain=demand/year=2026/month=11/day=09/dm_demand_zone_hour.json"));
        assertTrue(writtenObjects.containsKey("curated/domain=fleet/year=2026/month=11/day=09/dm_fleet.json"));
        assertTrue(writtenObjects.containsKey("curated/domain=users/year=2026/month=11/day=09/dm_users_DAY_2026-11-09.json"));
    }

    @Test
    void endToEndAggregatedMartsFromBuildUseCaseValidateAgainstAllSevenSchemas() throws IOException {
        Map<String, Object> directStartPayload = new LinkedHashMap<>();
        directStartPayload.put("rideId", "ride-2");
        directStartPayload.put("vehicleId", "veh-2");
        directStartPayload.put("vehicleType", "SCOOTER");
        directStartPayload.put("userId", "usr-2");
        directStartPayload.put("reservationId", null);
        directStartPayload.put("originZoneId", "triana");
        directStartPayload.put("startedAt", "2026-11-09T09:00:00Z");

        List<TrustedEvent> events = List.of(
                trustedEvent("e-u1", "2026-11-09T07:50:00Z", "UserRegistered", Map.of(
                        "userId", "usr-1", "emailHash", "a".repeat(64), "fullNameHash", "b".repeat(64), "role", "user")),
                trustedEvent("e-p1", "2026-11-09T07:55:00Z", "VehiclePurchased", Map.of(
                        "vehicleId", "veh-1", "vehicleType", "BIKE", "initialZoneId", "las-canteras")),
                trustedEvent("e-p2", "2026-11-09T07:56:00Z", "VehiclePurchased", Map.of(
                        "vehicleId", "veh-2", "vehicleType", "SCOOTER", "initialZoneId", "triana")),
                trustedEvent("e-p3", "2026-11-09T07:57:00Z", "VehiclePurchased", Map.of(
                        "vehicleId", "veh-3", "vehicleType", "BIKE", "initialZoneId", "las-canteras")),
                trustedEvent("e-r1", "2026-11-09T08:00:00Z", "VehicleReserved", Map.of(
                        "reservationId", "res-1", "vehicleId", "veh-1", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "las-canteras", "expiresAt", "2026-11-09T08:15:00Z")),
                trustedEvent("e-s1", "2026-11-09T08:02:00Z", "RideStarted", Map.of(
                        "rideId", "ride-1", "vehicleId", "veh-1", "vehicleType", "BIKE",
                        "userId", "usr-1", "reservationId", "res-1", "originZoneId", "las-canteras",
                        "startedAt", "2026-11-09T08:02:00Z")),
                trustedEvent("e-f1", "2026-11-09T08:12:00Z", "RideFinished", Map.ofEntries(
                        Map.entry("rideId", "ride-1"),
                        Map.entry("vehicleId", "veh-1"),
                        Map.entry("vehicleType", "BIKE"),
                        Map.entry("userId", "usr-1"),
                        Map.entry("originZoneId", "las-canteras"),
                        Map.entry("destinationZoneId", "triana"),
                        Map.entry("startedAt", "2026-11-09T08:02:00Z"),
                        Map.entry("finishedAt", "2026-11-09T08:12:00Z"),
                        Map.entry("durationSeconds", 600),
                        Map.entry("distanceKm", 2.4),
                        Map.entry("preliminaryCost", Map.of("amount", 2.8, "currency", "EUR")))),
                trustedEvent("e-r2", "2026-11-09T08:20:00Z", "VehicleReserved", Map.of(
                        "reservationId", "res-2", "vehicleId", "veh-3", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "las-canteras", "expiresAt", "2026-11-09T08:35:00Z")),
                trustedEvent("e-c2", "2026-11-09T08:25:00Z", "ReservationCancelled", Map.of(
                        "reservationId", "res-2", "vehicleId", "veh-3", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "las-canteras")),
                trustedEvent("e-r3", "2026-11-09T08:30:00Z", "VehicleReserved", Map.of(
                        "reservationId", "res-3", "vehicleId", "veh-3", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "las-canteras", "expiresAt", "2026-11-09T08:45:00Z")),
                trustedEvent("e-x3", "2026-11-09T08:45:00Z", "ReservationExpired", Map.of(
                        "reservationId", "res-3", "vehicleId", "veh-3", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "las-canteras")),
                trustedEvent("e-s2", "2026-11-09T09:00:00Z", "RideStarted", directStartPayload),
                trustedEvent("e-b2", "2026-11-09T09:05:00Z", "VehicleBatteryLow", Map.of(
                        "vehicleId", "veh-2", "vehicleType", "SCOOTER", "batteryLevel", 12,
                        "threshold", 15, "zoneId", "triana")),
                trustedEvent("e-f2", "2026-11-09T09:15:00Z", "RideFinished", Map.of(
                        "rideId", "ride-2", "vehicleId", "veh-2", "vehicleType", "SCOOTER",
                        "userId", "usr-2", "originZoneId", "triana", "destinationZoneId", "las-canteras",
                        "startedAt", "2026-11-09T09:00:00Z", "finishedAt", "2026-11-09T09:15:00Z",
                        "durationSeconds", 900, "preliminaryCost", Map.of("amount", 3.1, "currency", "EUR"))),
                trustedEvent("e-w2", "2026-11-09T09:20:00Z", "VehicleWithdrawnForMaintenance", Map.of(
                        "vehicleId", "veh-2", "vehicleType", "SCOOTER", "maintenanceOrderId", "mnt-1",
                        "reason", "LOW_BATTERY", "zoneId", "las-canteras")),
                trustedEvent("e-m2", "2026-11-09T09:50:00Z", "VehicleReturnedToService", Map.of(
                        "vehicleId", "veh-2", "vehicleType", "SCOOTER", "maintenanceOrderId", "mnt-1",
                        "workPerformed", List.of("RECHARGE", "INSPECTION"), "zoneId", "las-canteras",
                        "outOfServiceSeconds", 1800)),
                trustedEvent("e-oc", "2026-11-09T10:00:00Z", "RelocationOrderCreated", Map.of(
                        "relocationOrderId", "rel-1", "sourceZoneId", "triana", "targetZoneId", "las-canteras",
                        "vehicleType", "BIKE", "quantity", 1, "strategy", "PREDICTIVE_MODEL")),
                trustedEvent("e-od", "2026-11-09T10:20:00Z", "RelocationOrderCompleted", Map.of(
                        "relocationOrderId", "rel-1", "sourceZoneId", "triana", "targetZoneId", "las-canteras",
                        "vehicleType", "BIKE", "vehicleIds", List.of("veh-1"),
                        "createdAt", "2026-11-09T10:00:00Z", "completedAt", "2026-11-09T10:20:00Z",
                        "delaySeconds", 0)),
                trustedEvent("e-w3", "2026-11-09T10:30:00Z", "VehicleWithdrawnForMaintenance", Map.of(
                        "vehicleId", "veh-3", "vehicleType", "BIKE", "maintenanceOrderId", "mnt-2",
                        "reason", "VANDALISM", "zoneId", "las-canteras")),
                trustedEvent("e-ret", "2026-11-09T11:00:00Z", "VehicleRetired", Map.of(
                        "vehicleId", "veh-3", "vehicleType", "BIKE", "reason", "Irreparable")));

        Map<String, String> writtenObjects = new LinkedHashMap<>();
        S3CuratedMartWriter writer = new S3CuratedMartWriter(stubS3(writtenObjects), "urbanmove-datalake", json);
        BuildDataMartsUseCase useCase = new BuildDataMartsUseCase(
                new TrustedEventSource() {
                    @Override public List<TrustedEvent> readByKeys(List<String> keys) { return events; }
                    @Override public List<TrustedEvent> readByPrefix(String prefix) { return events; }
                },
                writer,
                noopAnalyticsMartStore(),
                noopBuilderStateStore(),
                (eventId, correlationId, processedAt) -> true,
                Clock.fixed(NOW, ZoneOffset.UTC));

        BuildDataMarts.Result result = useCase.execute(
                new BuildDataMarts.Command.RebuildFromPrefix("trusted/", "corr-contract"));

        assertTrue(result.martsWritten() > 0);
        validate("dm_demand.schema.json", writtenObjects.get("curated/domain=demand/latest.json"));
        validate("dm_demand.schema.json", writtenObjects.get("curated/domain=demand/latest_zone_hour.json"));
        validate("dm_fleet.schema.json", writtenObjects.get("curated/domain=fleet/latest.json"));
        validate("dm_maintenance.schema.json", writtenObjects.get("curated/domain=maintenance/latest.json"));
        validate("dm_operations.schema.json", writtenObjects.get("curated/domain=operations/latest.json"));
        validate("dm_rides.schema.json", writtenObjects.get("curated/domain=rides/latest.json"));
        validate("dm_reservations.schema.json", writtenObjects.get("curated/domain=reservations/latest.json"));
        validate("dm_users.schema.json", writtenObjects.get("curated/domain=users/latest.json"));
    }

    @Test
    void negativeSchemaAssertionsRejectInvalidMartPayloads() throws IOException {
        assertFalse(validateErrors("dm_demand.schema.json", "{\"unexpected\":true}").isEmpty());
        assertFalse(validateErrors("dm_fleet.schema.json", "{\"snapshotAt\":\"bad-date\",\"generatedAt\":\"2026-11-09T12:00:00Z\",\"items\":[]}").isEmpty());
        assertFalse(validateErrors("dm_users.schema.json", "{\"periodType\":\"INVALID\",\"period\":\"ALL\",\"generatedAt\":\"2026-11-09T12:00:00Z\",\"summary\":{},\"items\":[]}").isEmpty());
    }

    private List<String> validateErrors(String schemaFile, String rawJson) throws IOException {
        Schema schema = registry.getSchema(SchemaLocation.of(BASE_IRI + schemaFile));
        JsonNode node = json.readTree(rawJson);
        return schema.validate(node).stream()
                .map(e -> e.getInstanceLocation() + ": " + e.getMessage())
                .toList();
    }

    private static TrustedEvent trustedEvent(
            String eventId, String timestamp, String eventType, Map<String, Object> payload) {
        Instant ts = Instant.parse(timestamp);
        return new TrustedEvent(
                new EventEnvelope(eventId, ts, "urbanmove.test", eventType, "1.0.0", "corr-" + eventId),
                ts,
                false,
                payload);
    }

    private static AnalyticsMartStore noopAnalyticsMartStore() {
        return new AnalyticsMartStore() {
            @Override public void saveDemand(DemandMart mart) {}
            @Override public void saveFleet(FleetMart mart) {}
            @Override public void saveMaintenance(MaintenanceMart mart) {}
            @Override public void saveOperations(OperationsMart mart) {}
            @Override public void saveRides(RidesMart mart) {}
            @Override public void saveReservations(ReservationsMart mart) {}
            @Override public void saveUsers(UsersMart mart) {}
            @Override public void saveSummary(SummarySnapshot snapshot) {}
            @Override public void saveLatestPeriod(PeriodKey periodKey) {}
        };
    }

    private static BuilderStateStore noopBuilderStateStore() {
        return new BuilderStateStore() {
            @Override public Lookup<VehicleTracker> loadVehicle(VehicleId vehicleId) { return new Lookup.NotFound<>(); }
            @Override public void saveVehicle(VehicleTracker tracker) {}
            @Override public Lookup<ReservationRecord> loadReservation(String reservationId) { return new Lookup.NotFound<>(); }
            @Override public void saveReservation(ReservationRecord reservation) {}
            @Override public Lookup<RelocationOrderRecord> loadRelocationOrder(String relocationOrderId) { return new Lookup.NotFound<>(); }
            @Override public void saveRelocationOrder(RelocationOrderRecord order) {}
            @Override public Lookup<UserRoleState> loadUserRole(UserId userId) { return new Lookup.NotFound<>(); }
            @Override public void saveUserRole(UserRoleState userRoleState) {}
        };
    }

    private void validate(String schemaFile, String rawJson) throws IOException {
        Schema schema = registry.getSchema(SchemaLocation.of(BASE_IRI + schemaFile));
        JsonNode node = json.readTree(rawJson);
        var errors = schema.validate(node);
        assertEquals(List.of(), errors.stream().map(e -> e.getInstanceLocation() + ": " + e.getMessage()).toList(),
                "Schema validation failed for " + schemaFile);
    }

    private static S3Client stubS3(Map<String, String> writtenObjects) {
        return (S3Client) Proxy.newProxyInstance(
                S3Client.class.getClassLoader(),
                new Class<?>[]{S3Client.class},
                (proxy, method, args) -> {
                    if ("putObject".equals(method.getName())) {
                        PutObjectRequest req = (PutObjectRequest) args[0];
                        RequestBody body = (RequestBody) args[1];
                        byte[] bytes = body.contentStreamProvider().newStream().readAllBytes();
                        writtenObjects.put(req.key(), new String(bytes, StandardCharsets.UTF_8));
                        return PutObjectResponse.builder().build();
                    }
                    if ("close".equals(method.getName())) {
                        return null;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static String readResource(String iri) {
        try {
            URI uri = URI.create(iri);
            if (!SCHEMA_HOST.equals(uri.getHost())) {
                return null;
            }
            String path = uri.getPath();
            if (path == null || path.contains("..")) {
                return null;
            }
            try (InputStream stream = CuratedMartSchemaContractTest.class.getResourceAsStream(path)) {
                return stream == null ? null : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IllegalArgumentException | IOException e) {
            return null;
        }
    }
}
