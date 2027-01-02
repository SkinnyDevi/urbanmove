package com.urbanmove.identity.infrastructure.out.persistence.writing;

import static com.urbanmove.identity.infrastructure.out.persistence.writing.DynamoStub.stubDynamo;
import static com.urbanmove.identity.infrastructure.out.persistence.writing.DynamoStub.txCanceled;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.DeletedAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.UserDeletionWriter;
import com.urbanmove.identity.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.identity.infrastructure.out.persistence.IdentityTable;
import com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionItems;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

final class DynamoUserDeletionWriterTest {

    private static final Instant NOW = Instant.parse("2026-11-15T10:30:00.000Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final EventEnvelopes ENVELOPES = new EventEnvelopes(new ObjectMapper());
    private static final TransactionItems ITEMS =
            new TransactionItems(IdentityTable.TABLE_NAME, ENVELOPES, CLOCK);

    @Test
    void deleteAccountReturnsLastAdminConflictWhenAdminCounterConditionFails() {
        DynamoDbClient lastAdminStub = stubDynamo(req -> {
            throw txCanceled("None", "None", "ConditionalCheckFailed");
        });
        DynamoUserDeletionWriter writer = new DynamoUserDeletionWriter(lastAdminStub, ITEMS, _ -> true);
        DeletedAccount deletedAdmin = new DeletedAccount(
                new UserId("usr-admin-only"),
                RoleSet.of(Role.USER, Role.ADMIN),
                2L,
                NOW,
                NOW,
                NOW);

        UserDeletionWriter.DeleteAccountOutcome outcome =
                writer.deleteAccount(deletedAdmin, new EmailAddress("admin@example.com"), 1L);
        assertInstanceOf(UserDeletionWriter.DeleteAccountOutcome.LastAdminConflict.class, outcome);
    }

    @Test
    void aFailedAccountConditionIsNotFoundOnlyIfTheAccountDoesNotExist() {
        DynamoDbClient staleAccount = stubDynamo(req -> {
            throw txCanceled("ConditionalCheckFailed", "None");
        });
        DeletedAccount deleted = new DeletedAccount(
                new UserId("usr-stale"), RoleSet.of(Role.USER), 2L, NOW, NOW, NOW);
        EmailAddress email = new EmailAddress("stale@example.com");

        assertInstanceOf(
                UserDeletionWriter.DeleteAccountOutcome.ConcurrentUpdate.class,
                new DynamoUserDeletionWriter(staleAccount, ITEMS, _ -> true).deleteAccount(deleted, email, 1L));
        assertInstanceOf(
                UserDeletionWriter.DeleteAccountOutcome.NotFound.class,
                new DynamoUserDeletionWriter(staleAccount, ITEMS, _ -> false).deleteAccount(deleted, email, 1L));
    }
}
