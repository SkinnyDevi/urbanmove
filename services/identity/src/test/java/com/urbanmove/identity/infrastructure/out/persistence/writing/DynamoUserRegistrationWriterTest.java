package com.urbanmove.identity.infrastructure.out.persistence.writing;

import static com.urbanmove.identity.infrastructure.out.persistence.writing.DynamoStub.stubDynamo;
import static com.urbanmove.identity.infrastructure.out.persistence.writing.DynamoStub.txCanceled;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.DomainEvent;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.UserRegistrationWriter;
import com.urbanmove.identity.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.identity.infrastructure.out.persistence.IdentityTable;
import com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionItems;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

final class DynamoUserRegistrationWriterTest {

    private static final Instant NOW = Instant.parse("2026-11-15T10:30:00.000Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final EventEnvelopes ENVELOPES = new EventEnvelopes(new ObjectMapper());
    private static final TransactionItems ITEMS =
            new TransactionItems(IdentityTable.TABLE_NAME, ENVELOPES, CLOCK);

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

        DynamoUserRegistrationWriter writer = new DynamoUserRegistrationWriter(
                stub, ITEMS, 3, backoffs::add);
        UserRegistrationWriter.CreateRegistrationOutcome outcome = registerSample(writer);

        assertInstanceOf(UserRegistrationWriter.CreateRegistrationOutcome.Created.class, outcome);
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
        DynamoUserRegistrationWriter idemWriter = new DynamoUserRegistrationWriter(
                idemStub, ITEMS, 3, ms -> {});
        assertInstanceOf(UserRegistrationWriter.CreateRegistrationOutcome.IdempotencyKeyConflict.class, registerSample(idemWriter));
        assertEquals(2, idemAttempts.get());

        AtomicInteger emailAttempts = new AtomicInteger();
        DynamoDbClient emailStub = stubDynamo(req -> {
            if (emailAttempts.incrementAndGet() == 1) {
                throw txCanceled("None", "TransactionConflict", "None", "None");
            }
            throw txCanceled("None", "ConditionalCheckFailed", "None", "None");
        });
        DynamoUserRegistrationWriter emailWriter = new DynamoUserRegistrationWriter(
                emailStub, ITEMS, 3, ms -> {});
        assertInstanceOf(UserRegistrationWriter.CreateRegistrationOutcome.EmailConflict.class, registerSample(emailWriter));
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
        DynamoUserRegistrationWriter writer = new DynamoUserRegistrationWriter(
                alwaysConflict, ITEMS, maxRetries, backoffs::add);

        assertThrows(TransactionCanceledException.class, () -> registerSample(writer));
        assertEquals(maxRetries + 1, attempts.get());
        assertEquals(maxRetries, backoffs.size());
    }

    private static UserRegistrationWriter.CreateRegistrationOutcome registerSample(DynamoUserRegistrationWriter writer) {
        UserId userId = new UserId("usr-tx-001");
        EmailAddress email = new EmailAddress("tx@example.com");
        ActiveAccount account = new ActiveAccount(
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
}
