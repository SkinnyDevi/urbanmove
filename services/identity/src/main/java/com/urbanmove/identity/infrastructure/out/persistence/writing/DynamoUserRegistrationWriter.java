package com.urbanmove.identity.infrastructure.out.persistence.writing;

import static com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionRetrier.conditionFailed;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.UserRegistrationWriter;
import com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionItems;
import com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionRetrier;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Alta en DynamoDB: cuenta, candado de correo, clave de idempotencia y outbox. */
public final class DynamoUserRegistrationWriter implements UserRegistrationWriter {

    private static final Logger log = LoggerFactory.getLogger(DynamoUserRegistrationWriter.class);

    // Posición de cada ítem en su transacción: los motivos de cancelación llegan en el mismo orden.
    private static final int EMAIL_LOCK = 1;
    private static final int IDEMPOTENCY = 2;

    private final TransactionItems items;
    private final TransactionRetrier transactions;

    public DynamoUserRegistrationWriter(DynamoDbClient dynamo, TransactionItems items) {
        this(dynamo, items, TransactionRetrier.DEFAULT_MAX_RETRIES, TransactionRetrier::sleep);
    }

    DynamoUserRegistrationWriter(
            DynamoDbClient dynamo, TransactionItems items, int maxTxConflictRetries, LongConsumer sleeper) {
        this.items = Objects.requireNonNull(items, "items");
        this.transactions = new TransactionRetrier(dynamo, maxTxConflictRetries, sleeper, log);
    }

    @Override
    public CreateRegistrationOutcome createWithRegistration(
            ActiveAccount account,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events) {
        List<TransactWriteItem> transaction = new ArrayList<>();
        transaction.add(items.insertAccount(account));
        transaction.add(items.lockEmail(account.email(), account.userId()));
        transaction.add(items.idempotency(idempotencyKey, idempotencyRecord));
        events.forEach(event -> transaction.add(items.outbox(event)));
        if (account.roles().contains(Role.ADMIN)) {
            transaction.add(items.countOneMoreAdmin());
        }
        try {
            transactions.execute(transaction);
            return new CreateRegistrationOutcome.Created();
        } catch (TransactionCanceledException e) {
            return registrationFailure(e);
        }
    }

    /** La clave se mira antes que el correo: en dos altas idénticas simultáneas fallan ambas y debe ganar la repetición. */
    private static CreateRegistrationOutcome registrationFailure(TransactionCanceledException canceled) {
        if (conditionFailed(canceled, IDEMPOTENCY)) {
            return new CreateRegistrationOutcome.IdempotencyKeyConflict();
        }
        if (conditionFailed(canceled, EMAIL_LOCK)) {
            return new CreateRegistrationOutcome.EmailConflict();
        }
        throw canceled;
    }
}
