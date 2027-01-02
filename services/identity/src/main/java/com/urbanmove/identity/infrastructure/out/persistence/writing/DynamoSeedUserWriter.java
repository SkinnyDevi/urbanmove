package com.urbanmove.identity.infrastructure.out.persistence.writing;

import static com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionRetrier.conditionFailed;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.SeedUserWriter;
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

/** Adaptador DynamoDB que guarda las cuentas de demostración con su candado de correo y su outbox. */
public final class DynamoSeedUserWriter implements SeedUserWriter {

    private static final Logger log = LoggerFactory.getLogger(DynamoSeedUserWriter.class);
    private static final int ACCOUNT = 0;
    private static final int EMAIL_LOCK = 1;

    private final TransactionItems items;
    private final TransactionRetrier transactions;

    public DynamoSeedUserWriter(DynamoDbClient dynamo, TransactionItems items) {
        this.items = Objects.requireNonNull(items, "items");
        this.transactions = new TransactionRetrier(
                dynamo, TransactionRetrier.DEFAULT_MAX_RETRIES, TransactionRetrier::sleep, log);
    }

    @Override
    public CreateSeededOutcome createSeeded(ActiveAccount account, List<EventDispatcher.OutgoingEvent> events) {
        List<TransactWriteItem> transaction = new ArrayList<>();
        transaction.add(items.insertAccount(account));
        transaction.add(items.lockEmail(account.email(), account.userId()));
        events.forEach(event -> transaction.add(items.outbox(event)));
        if (account.roles().contains(Role.ADMIN)) {
            transaction.add(items.countOneMoreAdmin());
        }
        try {
            transactions.execute(transaction);
            return new CreateSeededOutcome.Created();
        } catch (TransactionCanceledException e) {
            if (conditionFailed(e, ACCOUNT) || conditionFailed(e, EMAIL_LOCK)) {
                return new CreateSeededOutcome.AlreadyExists();
            }
            throw e;
        }
    }
}
