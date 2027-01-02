package com.urbanmove.identity.infrastructure.out.persistence.writing;

import static com.urbanmove.identity.infrastructure.out.persistence.writing.DynamoStub.stubDynamo;
import static com.urbanmove.identity.infrastructure.out.persistence.writing.DynamoStub.txCanceled;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.UserRolesWriter;
import com.urbanmove.identity.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.identity.infrastructure.out.persistence.IdentityTable;
import com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionItems;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionConflictException;

final class DynamoUserRolesWriterTest {

    private static final Instant NOW = Instant.parse("2026-11-15T10:30:00.000Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final EventEnvelopes ENVELOPES = new EventEnvelopes(new ObjectMapper());
    private static final TransactionItems ITEMS =
            new TransactionItems(IdentityTable.TABLE_NAME, ENVELOPES, CLOCK);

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

        DynamoUserRolesWriter writer = new DynamoUserRolesWriter(
                conflictingPut, IdentityTable.TABLE_NAME, ITEMS, _ -> true);
        ActiveAccount updated = new ActiveAccount(
                new UserId("usr-tx-002"),
                new EmailAddress("roles@example.com"),
                new PasswordHash("pbkdf2_sha512$210000$salt$hash"),
                RoleSet.of(Role.USER, Role.MAINTENANCE),
                2L,
                NOW,
                NOW);

        UserRolesWriter.UpdateRolesOutcome outcome = writer.updateRoles(updated, RoleSet.of(Role.USER), 1L);
        assertInstanceOf(UserRolesWriter.UpdateRolesOutcome.ConcurrentUpdate.class, outcome);
    }

    @Test
    void updateRolesReturnsLastAdminConflictWhenAdminCounterConditionFails() {
        DynamoDbClient lastAdminStub = stubDynamo(req -> {
            throw txCanceled("None", "ConditionalCheckFailed");
        });
        DynamoUserRolesWriter writer = new DynamoUserRolesWriter(
                lastAdminStub, IdentityTable.TABLE_NAME, ITEMS, _ -> true);
        ActiveAccount demoted = new ActiveAccount(
                new UserId("usr-admin-only"),
                new EmailAddress("admin@example.com"),
                new PasswordHash("pbkdf2_sha512$210000$salt$hash"),
                RoleSet.of(Role.USER),
                2L,
                NOW,
                NOW);

        UserRolesWriter.UpdateRolesOutcome outcome =
                writer.updateRoles(demoted, RoleSet.of(Role.USER, Role.ADMIN), 1L);
        assertInstanceOf(UserRolesWriter.UpdateRolesOutcome.LastAdminConflict.class, outcome);
    }

    @Test
    void aFailedAccountConditionIsNotFoundOnlyIfTheAccountDoesNotExist() {
        DynamoDbClient staleAccount = stubDynamo(req -> {
            throw txCanceled("ConditionalCheckFailed", "None");
        });
        ActiveAccount promoted = new ActiveAccount(
                new UserId("usr-stale"),
                new EmailAddress("stale@example.com"),
                new PasswordHash("pbkdf2_sha512$210000$salt$hash"),
                RoleSet.of(Role.ADMIN),
                2L,
                NOW,
                NOW);

        assertInstanceOf(
                UserRolesWriter.UpdateRolesOutcome.ConcurrentUpdate.class,
                new DynamoUserRolesWriter(staleAccount, IdentityTable.TABLE_NAME, ITEMS, _ -> true)
                        .updateRoles(promoted, RoleSet.of(Role.USER), 1L));
        assertInstanceOf(
                UserRolesWriter.UpdateRolesOutcome.NotFound.class,
                new DynamoUserRolesWriter(staleAccount, IdentityTable.TABLE_NAME, ITEMS, _ -> false)
                        .updateRoles(promoted, RoleSet.of(Role.USER), 1L));
    }
}
