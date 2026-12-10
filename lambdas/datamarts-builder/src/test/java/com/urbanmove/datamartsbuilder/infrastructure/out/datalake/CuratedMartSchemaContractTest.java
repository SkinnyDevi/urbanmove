package com.urbanmove.datamartsbuilder.infrastructure.out.datalake;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;

import com.urbanmove.datamartsbuilder.architecture.model.common.MaintenanceWork;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.RelocationStrategy;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserRole;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneRef;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;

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
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
