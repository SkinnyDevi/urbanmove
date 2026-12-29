package com.urbanmove.incidents.infrastructure.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.api.AwsCredentials;
import com.urbanmove.incidents.http.BrokenServer;
import com.urbanmove.incidents.http.BrokenServer.Ending;
import com.urbanmove.incidents.infrastructure.aws.AwsClients;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Dependencias que aceptan la conexión y no terminan de contestar. */
class HungDependenciesTest extends HealthScenario {

    private static final Duration LIMIT = Duration.ofSeconds(2);
    private static final Duration MARGIN = Duration.ofMillis(800);

    @ParameterizedTest
    @ValueSource(strings = {"", "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nhalf"})
    void allTogetherTakeTwoSecondsAndTheirConnectionsAreClosed(String partialReply) throws Exception {
        AwsCredentials.useTestOnes();
        try (BrokenServer dynamo = new BrokenServer(partialReply, Ending.SILENCE);
                BrokenServer services = new BrokenServer(partialReply, Ending.SILENCE);
                DynamoDbClient client = new AwsClients("us-east-1", Optional.of(dynamo.url().base())).dynamoDb()) {
            long start = System.nanoTime();
            HttpResponse<String> response = healthWith(
                    new TableCheck(client, "incidents"),
                    service("availability", services.url()),
                    service("maintenance", services.url()));
            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
            assertEquals(503, response.statusCode());
            assertTrue(elapsed.compareTo(LIMIT.plus(MARGIN)) < 0, elapsed::toString);
            assertTrue(services.clientClosed(2));
            assertTrue(dynamo.clientClosed(dynamo.requests()));
            assertEquals(3, logs.all().size());
        }
    }

    @Test
    void aStuckCheckIsInterruptedWithoutHidingTheOthers() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);
        DependencyCheck stuck = new FakeCheck("stuck", () -> {
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException abandoned) {
                interrupted.countDown();
            }
            return new ProbeResult.Up();
        });
        HttpResponse<String> response = healthWith(stuck, new FakeCheck("quick", ProbeResult.Up::new));
        assertEquals("{\"stuck\":\"DOWN\",\"quick\":\"UP\"}", json(response.body()).path("checks").toString());
        assertTrue(interrupted.await(5, TimeUnit.SECONDS));
        assertEquals("stuck: no answer in 2000 ms", reasonOf(logs.next()));
    }

    @Test
    void theChecksRunAtTheSameTime() {
        CountDownLatch everyoneStarted = new CountDownLatch(3);
        List<String> names = List.of("one", "two", "three");
        DependencyCheck[] checks = names.stream()
                .map(name -> new FakeCheck(name, () -> meetAt(everyoneStarted)))
                .toArray(DependencyCheck[]::new);
        assertEquals(200, healthWith(checks).statusCode());
        assertEquals(List.of(), logs.all());
    }

    private static ProbeResult meetAt(CountDownLatch everyoneStarted) {
        everyoneStarted.countDown();
        try {
            everyoneStarted.await();
            return new ProbeResult.Up();
        } catch (InterruptedException alone) {
            return new ProbeResult.Down("alone");
        }
    }

    /** Dependencia crítica que hace lo que diga el test. */
    private record FakeCheck(String name, Supplier<ProbeResult> work) implements DependencyCheck {

        @Override
        public boolean critical() {
            return true;
        }

        @Override
        public ProbeResult probe(UUID correlationId) {
            return work.get();
        }
    }
}
