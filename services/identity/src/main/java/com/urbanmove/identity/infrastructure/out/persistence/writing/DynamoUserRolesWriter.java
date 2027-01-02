package com.urbanmove.identity.infrastructure.out.persistence.writing;

import static com.urbanmove.identity.infrastructure.out.persistence.item.AttributeValues.n;
import static com.urbanmove.identity.infrastructure.out.persistence.item.AttributeValues.s;
import static com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionItems.ACTIVE_VERSION_CONDITION;
import static com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionRetrier.conditionFailed;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.UserRolesWriter;
import com.urbanmove.identity.infrastructure.out.persistence.IdentityTable;
import com.urbanmove.identity.infrastructure.out.persistence.item.UserItems;
import com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionItems;
import com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionRetrier;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactionConflictException;

/** Cambio de roles en DynamoDB; solo usa una transacción si varía el número de administradores. */
public final class DynamoUserRolesWriter implements UserRolesWriter {

    private static final Logger log = LoggerFactory.getLogger(DynamoUserRolesWriter.class);

    // Posición de cada ítem en su transacción: los motivos de cancelación llegan en el mismo orden.
    private static final int ACCOUNT = 0;
    private static final int ADMIN_COUNT = 1;

    private final DynamoDbClient dynamo;
    private final String table;
    private final TransactionItems items;
    private final TransactionRetrier transactions;

    public DynamoUserRolesWriter(DynamoDbClient dynamo, String table, TransactionItems items) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
        this.items = Objects.requireNonNull(items, "items");
        this.transactions = new TransactionRetrier(
                dynamo, TransactionRetrier.DEFAULT_MAX_RETRIES, TransactionRetrier::sleep, log);
    }

    @Override
    public UpdateRolesOutcome updateRoles(
            ActiveAccount updatedAccount, RoleSet previousRoles, long expectedVersion) {
        boolean sameAdmins = previousRoles.contains(Role.ADMIN) == updatedAccount.roles().contains(Role.ADMIN);
        return sameAdmins
                ? replaceRoles(updatedAccount, expectedVersion)
                : replaceRolesAndCountAdmins(updatedAccount, expectedVersion);
    }

    private UpdateRolesOutcome replaceRoles(ActiveAccount updated, long expectedVersion) {
        try {
            dynamo.putItem(r -> r.tableName(table)
                    .item(UserItems.toItem(updated))
                    .conditionExpression(ACTIVE_VERSION_CONDITION)
                    .expressionAttributeNames(Map.of("#status", "status"))
                    .expressionAttributeValues(Map.of(":expected", n(expectedVersion), ":active", s("ACTIVE"))));
            return new UpdateRolesOutcome.Updated();
        } catch (ConditionalCheckFailedException _) {
            return staleUpdate(updated.userId());
        } catch (TransactionConflictException _) {
            return new UpdateRolesOutcome.ConcurrentUpdate();
        }
    }

    private UpdateRolesOutcome replaceRolesAndCountAdmins(ActiveAccount updated, long expectedVersion) {
        boolean promoted = updated.roles().contains(Role.ADMIN);
        try {
            transactions.execute(List.of(
                    items.replaceActive(updated, expectedVersion),
                    promoted ? items.countOneMoreAdmin() : items.countOneLessAdmin()));
            return new UpdateRolesOutcome.Updated();
        } catch (TransactionCanceledException e) {
            if (conditionFailed(e, ACCOUNT)) {
                return staleUpdate(updated.userId());
            }
            if (!promoted && conditionFailed(e, ADMIN_COUNT)) {
                return new UpdateRolesOutcome.LastAdminConflict();
            }
            throw e;
        }
    }

    private UpdateRolesOutcome staleUpdate(UserId userId) {
        return IdentityTable.userExists(dynamo, table, userId)
                ? new UpdateRolesOutcome.ConcurrentUpdate()
                : new UpdateRolesOutcome.NotFound();
    }
}
