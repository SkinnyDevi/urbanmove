package com.urbanmove.identity.infrastructure.out.persistence.writing;

import static com.urbanmove.identity.infrastructure.out.persistence.writing.DynamoStub.stubDynamo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
import com.urbanmove.identity.architecture.ports.out.persistence.writing.SeedUserWriter;
import com.urbanmove.identity.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.identity.infrastructure.out.persistence.IdentityTable;
import com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionItems;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;

final class DynamoSeedUserWriterTest {

    private static final Instant NOW = Instant.parse("2026-11-15T10:30:00.000Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final EventEnvelopes ENVELOPES = new EventEnvelopes(new ObjectMapper());
    private static final TransactionItems ITEMS =
            new TransactionItems(IdentityTable.TABLE_NAME, ENVELOPES, CLOCK);

    @Test
    void createSeededAdminIncrementsActiveAdminCounterInSameTransaction() {
        List<TransactWriteItemsRequest> captured = new ArrayList<>();
        DynamoDbClient capturingStub = stubDynamo(req -> {
            captured.add(req);
            return TransactWriteItemsResponse.builder().build();
        });
        DynamoSeedUserWriter writer = new DynamoSeedUserWriter(capturingStub, ITEMS);
        UserId adminId = new UserId("usr-seed-admin");
        EmailAddress email = new EmailAddress("seed-admin@example.com");
        ActiveAccount adminAccount = new ActiveAccount(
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

        SeedUserWriter.CreateSeededOutcome outcome = writer.createSeeded(adminAccount, List.of(event));

        assertInstanceOf(SeedUserWriter.CreateSeededOutcome.Created.class, outcome);
        assertEquals(1, captured.size());
        boolean incrementsAdminCounter = captured.get(0).transactItems().stream()
                .anyMatch(item -> item.update() != null
                        && IdentityTable.ACTIVE_ADMINS_KEY.equals(item.update().key().get(IdentityTable.PK).s())
                        && item.update().updateExpression().contains(IdentityTable.ACTIVE_ADMIN_COUNT));
        assertTrue(incrementsAdminCounter, "Expected META#ACTIVE_ADMINS increment in createSeeded transaction");
    }
}
