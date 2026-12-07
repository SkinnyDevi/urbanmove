package com.urbanmove.profiles.infrastructure.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.profiles.architecture.model.profile.EmailAddress;
import com.urbanmove.profiles.architecture.model.profile.FullName;
import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileWriter.CreateFromEventOutcome;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Tests unitarios de DynamoProfileWriter: reintentos ante TransactionConflict y orden PROCESSED# antes de PROFILE#. */
final class DynamoProfileWriterTest {

    private static final Instant NOW = Instant.parse("2026-11-15T10:30:00.123Z");

    @Test
    void retriesOnTransactionConflictAndSucceeds() {
        AtomicInteger attempts = new AtomicInteger();
        List<Long> sleeps = new ArrayList<>();
        DynamoDbClient stub = stubClient(req -> {
            if (attempts.incrementAndGet() == 1) {
                throw canceled("TransactionConflict", "None");
            }
            return TransactWriteItemsResponse.builder().build();
        });
        DynamoProfileWriter writer = new DynamoProfileWriter(stub, "urbanmove-profiles", 3, sleeps::add);

        CreateFromEventOutcome outcome = writer.createFromEvent(sampleProfile(), UUID.randomUUID(), NOW);

        assertInstanceOf(CreateFromEventOutcome.Created.class, outcome);
        assertEquals(2, attempts.get());
        assertEquals(1, sleeps.size());
        assertTrue(sleeps.get(0) >= 20L && sleeps.get(0) <= 100L);
    }

    @Test
    void retriesOnTransactionConflictAndResolvesDuplicateEvent() {
        AtomicInteger attempts = new AtomicInteger();
        List<Long> sleeps = new ArrayList<>();
        DynamoDbClient stub = stubClient(req -> {
            if (attempts.incrementAndGet() == 1) {
                throw canceled("None", "TransactionConflict");
            }
            throw canceled("ConditionalCheckFailed", "None");
        });
        DynamoProfileWriter writer = new DynamoProfileWriter(stub, "urbanmove-profiles", 3, sleeps::add);

        CreateFromEventOutcome outcome = writer.createFromEvent(sampleProfile(), UUID.randomUUID(), NOW);

        assertInstanceOf(CreateFromEventOutcome.DuplicateEvent.class, outcome);
        assertEquals(2, attempts.get());
        assertEquals(1, sleeps.size());
    }

    @Test
    void checksProcessedConditionFailureBeforeProfileConditionFailure() {
        DynamoDbClient stub = stubClient(req -> {
            throw canceled("ConditionalCheckFailed", "ConditionalCheckFailed");
        });
        DynamoProfileWriter writer = new DynamoProfileWriter(stub, "urbanmove-profiles", 3, ms -> {});

        CreateFromEventOutcome outcome = writer.createFromEvent(sampleProfile(), UUID.randomUUID(), NOW);

        assertInstanceOf(CreateFromEventOutcome.DuplicateEvent.class, outcome);
    }

    @Test
    void rethrowsTransactionCanceledExceptionWhenConflictRetriesAreExhausted() {
        AtomicInteger attempts = new AtomicInteger();
        List<Long> sleeps = new ArrayList<>();
        DynamoDbClient stub = stubClient(req -> {
            attempts.incrementAndGet();
            throw canceled("TransactionConflict", "None");
        });
        int maxRetries = 3;
        DynamoProfileWriter writer = new DynamoProfileWriter(
                stub, "urbanmove-profiles", maxRetries, sleeps::add);

        assertThrows(
                TransactionCanceledException.class,
                () -> writer.createFromEvent(sampleProfile(), UUID.randomUUID(), NOW));
        assertEquals(maxRetries + 1, attempts.get());
        assertEquals(maxRetries, sleeps.size());
    }

    private static Profile.Active sampleProfile() {
        return Profile.fromRegistration(
                new UserId("usr-0007"),
                new EmailAddress("laura@example.com"),
                new FullName("Laura Santana"),
                NOW);
    }

    private static TransactionCanceledException canceled(String firstCode, String secondCode) {
        return TransactionCanceledException.builder()
                .message("Transaction cancelled")
                .cancellationReasons(
                        CancellationReason.builder().code(firstCode).build(),
                        CancellationReason.builder().code(secondCode).build())
                .build();
    }

    private static DynamoDbClient stubClient(
            Function<TransactWriteItemsRequest, TransactWriteItemsResponse> handler) {
        return new DynamoDbClient() {
            @Override
            public String serviceName() {
                return "dynamodb";
            }

            @Override
            public void close() {
            }

            @Override
            public TransactWriteItemsResponse transactWriteItems(TransactWriteItemsRequest request) {
                return handler.apply(request);
            }
        };
    }
}
