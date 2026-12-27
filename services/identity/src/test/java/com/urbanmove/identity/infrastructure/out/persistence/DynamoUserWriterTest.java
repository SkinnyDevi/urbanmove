package com.urbanmove.identity.infrastructure.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.DomainEvent;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.identity.architecture.ports.out.persistence.UserWriter;
import com.urbanmove.identity.infrastructure.out.events.EventEnvelopes;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactionConflictException;

final class DynamoUserWriterTest {

    private static final Instant NOW = Instant.parse("2026-11-15T10:30:00.000Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final EventEnvelopes ENVELOPES = new EventEnvelopes(new ObjectMapper());

    @Test
    void retriesTransactionConflictAndSucceedsOnNextAttempt() {
        AtomicInteger attempts = new AtomicInteger();
        List<Long> backoffs = new ArrayList<>();
        DynamoDbClient stub = stubDynamo(req -> {
            if (attempts.incrementAndGet() == 1) {
                throw txCanceled("None", "TransactionConflict", "None", "None");
            }
            return TransactWriteItemsResponse.builder().build();
        });

        DynamoUserWriter writer = new DynamoUserWriter(
                stub, IdentityTable.TABLE_NAME, ENVELOPES, CLOCK, 3, backoffs::add);
        UserWriter.CreateRegistrationOutcome outcome = registerSample(writer);

        assertInstanceOf(UserWriter.CreateRegistrationOutcome.Created.class, outcome);
        assertEquals(2, attempts.get());
        assertEquals(1, backoffs.size());
        assertTrue(backoffs.get(0) >= 20L && backoffs.get(0) <= 100L, "backoff=" + backoffs.get(0));
    }

    @Test
    void retriesTransactionConflictAndResolvesIdempotencyAndEmailConflictsCleanly() {
        AtomicInteger idemAttempts = new AtomicInteger();
        DynamoDbClient idemStub = stubDynamo(req -> {
            if (idemAttempts.incrementAndGet() == 1) {
                throw txCanceled("None", "None", "TransactionConflict", "None");
            }
            // Ambos EMAIL# (1) e IDEMPOTENCY# (2) fallan: IDEMPOTENCY# tiene prioridad.
            throw txCanceled("None", "ConditionalCheckFailed", "ConditionalCheckFailed", "None");
        });
        DynamoUserWriter idemWriter = new DynamoUserWriter(
                idemStub, IdentityTable.TABLE_NAME, ENVELOPES, CLOCK, 3, ms -> {});
        assertInstanceOf(UserWriter.CreateRegistrationOutcome.IdempotencyKeyConflict.class, registerSample(idemWriter));
        assertEquals(2, idemAttempts.get());

        AtomicInteger emailAttempts = new AtomicInteger();
        DynamoDbClient emailStub = stubDynamo(req -> {
            if (emailAttempts.incrementAndGet() == 1) {
                throw txCanceled("None", "TransactionConflict", "None", "None");
            }
            throw txCanceled("None", "ConditionalCheckFailed", "None", "None");
        });
        DynamoUserWriter emailWriter = new DynamoUserWriter(
                emailStub, IdentityTable.TABLE_NAME, ENVELOPES, CLOCK, 3, ms -> {});
        assertInstanceOf(UserWriter.CreateRegistrationOutcome.EmailConflict.class, registerSample(emailWriter));
        assertEquals(2, emailAttempts.get());
    }

    @Test
    void rethrowsTransactionCanceledAfterExhaustingTransactionConflictRetries() {
        AtomicInteger attempts = new AtomicInteger();
        List<Long> backoffs = new ArrayList<>();
        DynamoDbClient alwaysConflict = stubDynamo(req -> {
            attempts.incrementAndGet();
            throw txCanceled("None", "TransactionConflict", "None", "None");
        });

        int maxRetries = 3;
        DynamoUserWriter writer = new DynamoUserWriter(
                alwaysConflict, IdentityTable.TABLE_NAME, ENVELOPES, CLOCK, maxRetries, backoffs::add);

        assertThrows(TransactionCanceledException.class, () -> registerSample(writer));
        assertEquals(maxRetries + 1, attempts.get());
        assertEquals(maxRetries, backoffs.size());
    }

    @Test
    void updateRolesTranslatesTransactionConflictExceptionToConcurrentUpdate() {
        DynamoDbClient conflictingPut = new DynamoDbClient() {
            @Override
            public PutItemResponse putItem(PutItemRequest request) {
                throw TransactionConflictException.builder()
                        .message("Transaction is ongoing for the item")
                        .build();
            }

            @Override
            public String serviceName() {
                return "dynamodb";
            }

            @Override
            public void close() {
            }
        };

        DynamoUserWriter writer = new DynamoUserWriter(
                conflictingPut, IdentityTable.TABLE_NAME, ENVELOPES, CLOCK, 3, ms -> {});
        UserAccount.Active updated = new UserAccount.Active(
                new UserId("usr-tx-002"),
                new EmailAddress("roles@example.com"),
                new PasswordHash("pbkdf2_sha512$210000$salt$hash"),
                RoleSet.of(Role.USER, Role.MAINTENANCE),
                2L,
                NOW,
                NOW);

        UserWriter.UpdateRolesOutcome outcome = writer.updateRoles(updated, RoleSet.of(Role.USER), 1L);
        assertInstanceOf(UserWriter.UpdateRolesOutcome.ConcurrentUpdate.class, outcome);
    }

    @Test
    void updateRolesReturnsLastAdminConflictWhenAdminCounterConditionFails() {
        DynamoDbClient lastAdminStub = stubDynamo(req -> {
            throw txCanceled("None", "ConditionalCheckFailed");
        });
        DynamoUserWriter writer = new DynamoUserWriter(
                lastAdminStub, IdentityTable.TABLE_NAME, ENVELOPES, CLOCK, 3, ms -> {});
        UserAccount.Active demoted = new UserAccount.Active(
                new UserId("usr-admin-only"),
                new EmailAddress("admin@example.com"),
                new PasswordHash("pbkdf2_sha512$210000$salt$hash"),
                RoleSet.of(Role.USER),
                2L,
                NOW,
                NOW);

        UserWriter.UpdateRolesOutcome outcome =
                writer.updateRoles(demoted, RoleSet.of(Role.USER, Role.ADMIN), 1L);
        assertInstanceOf(UserWriter.UpdateRolesOutcome.LastAdminConflict.class, outcome);
    }

    @Test
    void deleteAccountReturnsLastAdminConflictWhenAdminCounterConditionFails() {
        DynamoDbClient lastAdminStub = stubDynamo(req -> {
            throw txCanceled("None", "None", "ConditionalCheckFailed");
        });
        DynamoUserWriter writer = new DynamoUserWriter(
                lastAdminStub, IdentityTable.TABLE_NAME, ENVELOPES, CLOCK, 3, ms -> {});
        UserAccount.Deleted deletedAdmin = new UserAccount.Deleted(
                new UserId("usr-admin-only"),
                RoleSet.of(Role.USER, Role.ADMIN),
                2L,
                NOW,
                NOW,
                NOW);

        UserWriter.DeleteAccountOutcome outcome =
                writer.deleteAccount(deletedAdmin, new EmailAddress("admin@example.com"), 1L);
        assertInstanceOf(UserWriter.DeleteAccountOutcome.LastAdminConflict.class, outcome);
    }

    @Test
    void createSeededAdminIncrementsActiveAdminCounterInSameTransaction() {
        List<TransactWriteItemsRequest> captured = new ArrayList<>();
        DynamoDbClient capturingStub = stubDynamo(req -> {
            captured.add(req);
            return TransactWriteItemsResponse.builder().build();
        });
        DynamoUserWriter writer = new DynamoUserWriter(
                capturingStub, IdentityTable.TABLE_NAME, ENVELOPES, CLOCK, 3, ms -> {});
        UserId adminId = new UserId("usr-seed-admin");
        EmailAddress email = new EmailAddress("seed-admin@example.com");
        UserAccount.Active adminAccount = new UserAccount.Active(
                adminId,
                email,
                new PasswordHash("pbkdf2_sha512$210000$salt$hash"),
                RoleSet.of(Role.ADMIN),
                1L,
                NOW,
                NOW);
        EventDispatcher.OutgoingEvent event = new EventDispatcher.OutgoingEvent(
                UUID.randomUUID(),
                UUID.randomUUID(),
                new DomainEvent.UserRegistered(adminId, email, new FullName("Seed Admin"), Role.ADMIN, NOW));

        UserWriter.CreateSeededOutcome outcome = writer.createSeeded(adminAccount, List.of(event));

        assertInstanceOf(UserWriter.CreateSeededOutcome.Created.class, outcome);
        assertEquals(1, captured.size());
        boolean incrementsAdminCounter = captured.get(0).transactItems().stream()
                .anyMatch(item -> item.update() != null
                        && IdentityTable.ACTIVE_ADMINS_KEY.equals(item.update().key().get(IdentityTable.PK).s())
                        && item.update().updateExpression().contains(IdentityTable.ACTIVE_ADMIN_COUNT));
        assertTrue(incrementsAdminCounter, "Expected META#ACTIVE_ADMINS increment in createSeeded transaction");
    }

    private static UserWriter.CreateRegistrationOutcome registerSample(DynamoUserWriter writer) {
        UserId userId = new UserId("usr-tx-001");
        EmailAddress email = new EmailAddress("tx@example.com");
        UserAccount.Active account = new UserAccount.Active(
                userId,
                email,
                new PasswordHash("pbkdf2_sha512$210000$salt$hash"),
                RoleSet.of(Role.USER),
                1L,
                NOW,
                NOW);
        IdempotencyStore.IdempotencyRecord record =
                new IdempotencyStore.IdempotencyRecord("REGISTER_USER", "fp-123", userId);
        EventDispatcher.OutgoingEvent event = new EventDispatcher.OutgoingEvent(
                UUID.randomUUID(),
                UUID.randomUUID(),
                new DomainEvent.UserRegistered(userId, email, new FullName("Tx User"), Role.USER, NOW));
        return writer.createWithRegistration(account, UUID.randomUUID(), record, List.of(event));
    }

    private static TransactionCanceledException txCanceled(String... codes) {
        List<CancellationReason> reasons = new ArrayList<>();
        for (String code : codes) {
            reasons.add(CancellationReason.builder().code(code).build());
        }
        return TransactionCanceledException.builder()
                .message("Transaction cancelled")
                .cancellationReasons(reasons)
                .build();
    }

    private static DynamoDbClient stubDynamo(
            Function<TransactWriteItemsRequest, TransactWriteItemsResponse> transactHandler) {
        return new DynamoDbClient() {
            @Override
            public TransactWriteItemsResponse transactWriteItems(TransactWriteItemsRequest request) {
                return transactHandler.apply(request);
            }

            @Override
            public String serviceName() {
                return "dynamodb";
            }

            @Override
            public void close() {
            }
        };
    }
}
