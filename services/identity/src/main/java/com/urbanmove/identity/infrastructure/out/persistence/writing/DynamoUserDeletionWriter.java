package com.urbanmove.identity.infrastructure.out.persistence.writing;

import static com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionRetrier.conditionFailed;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.DeletedAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.UserDeletionWriter;
import com.urbanmove.identity.infrastructure.out.persistence.IdentityTable;
import com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionItems;
import com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionRetrier;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Baja lógica en DynamoDB: la cuenta pierde sus datos personales y su correo queda libre. */
public final class DynamoUserDeletionWriter implements UserDeletionWriter {

    private static final Logger log = LoggerFactory.getLogger(DynamoUserDeletionWriter.class);

    // Posición de cada ítem en su transacción: los motivos de cancelación llegan en el mismo orden.
    private static final int ACCOUNT = 0;
    private static final int EMAIL_LOCK = 1;
    private static final int ADMIN_COUNT = 2;

    private final DynamoDbClient dynamo;
    private final String table;
    private final TransactionItems items;
    private final TransactionRetrier transactions;

    public DynamoUserDeletionWriter(DynamoDbClient dynamo, String table, TransactionItems items) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
        this.items = Objects.requireNonNull(items, "items");
        this.transactions = new TransactionRetrier(
                dynamo, TransactionRetrier.DEFAULT_MAX_RETRIES, TransactionRetrier::sleep, log);
    }

    @Override
    public DeleteAccountOutcome deleteAccount(
            DeletedAccount deletedAccount, EmailAddress releasedEmail, long expectedVersion) {
        boolean wasAdmin = deletedAccount.roles().contains(Role.ADMIN);
        List<TransactWriteItem> transaction = new ArrayList<>();
        transaction.add(items.replaceActive(deletedAccount, expectedVersion));
        transaction.add(items.releaseEmail(releasedEmail, deletedAccount.userId()));
        if (wasAdmin) {
            transaction.add(items.countOneLessAdmin());
        }
        try {
            transactions.execute(transaction);
            return new DeleteAccountOutcome.Deleted();
        } catch (TransactionCanceledException e) {
            return deletionFailure(e, deletedAccount.userId(), wasAdmin);
        }
    }

    private DeleteAccountOutcome deletionFailure(
            TransactionCanceledException canceled, UserId userId, boolean wasAdmin) {
        if (conditionFailed(canceled, ACCOUNT) || conditionFailed(canceled, EMAIL_LOCK)) {
            return IdentityTable.userExists(dynamo, table, userId)
                    ? new DeleteAccountOutcome.ConcurrentUpdate()
                    : new DeleteAccountOutcome.NotFound();
        }
        if (wasAdmin && conditionFailed(canceled, ADMIN_COUNT)) {
            return new DeleteAccountOutcome.LastAdminConflict();
        }
        throw canceled;
    }
}
