package com.urbanmove.zones.infrastructure.aws;

import static org.junit.jupiter.api.Assertions.*;

import com.urbanmove.zones.application.SeedZonesUseCase;
import com.urbanmove.zones.domain.GeoPoint;
import com.urbanmove.zones.domain.Zone;
import com.urbanmove.zones.domain.ZoneId;
import com.urbanmove.zones.infrastructure.dynamo.DynamoZoneRepository;
import com.urbanmove.zones.infrastructure.dynamo.ZonesTable;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemResponse;

/** La carga inicial se repite si una escritura agota su timeout, sin duplicar lo ya escrito. */
class StartupSeedRetryTest {

    @Test
    void aWriteTimeoutDuringTheSeedIsRetriedUntilEveryZoneIsStored() {
        SlowOnSecondWrite dynamo = new SlowOnSecondWrite();
        SeedZonesUseCase seed = new SeedZonesUseCase(
                () -> List.of(zone("triana"), zone("tafira"), zone("vegueta")),
                new DynamoZoneRepository(dynamo, "zones", Clock.systemUTC()));
        List<Long> pauses = new ArrayList<>();

        StartupWait.untilAnswers(seed::execute, Duration.ofMinutes(2), pauses::add);

        assertEquals(Set.of("ZONE#triana", "ZONE#tafira", "ZONE#vegueta"), dynamo.stored);
        assertEquals(1, pauses.size());
    }

    private static Zone zone(String id) {
        return new Zone(new ZoneId(id), id, new GeoPoint(28.1, -15.4), 500, 20, List.of());
    }

    private static final class SlowOnSecondWrite implements DynamoDbClient {
        private final Set<String> stored = new LinkedHashSet<>();
        private int writes;

        @Override
        public PutItemResponse putItem(PutItemRequest request) {
            if (++writes == 2) {
                throw ApiCallTimeoutException.create(3_000);
            }
            if (!stored.add(request.item().get(ZonesTable.PK).s())) {
                throw ConditionalCheckFailedException.builder().message("exists").build();
            }
            return PutItemResponse.builder().build();
        }

        @Override
        public String serviceName() {
            return "dynamodb";
        }

        @Override
        public void close() {
        }
    }
}
