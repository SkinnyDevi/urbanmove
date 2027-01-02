package com.urbanmove.identity.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.identity.infrastructure.out.events.OutboxRelay;
import com.urbanmove.identity.infrastructure.out.events.OutboxStore;
import com.urbanmove.identity.infrastructure.out.events.SnsOutboxPublisher;
import com.urbanmove.identity.infrastructure.out.persistence.DynamoIdempotencyStore;
import com.urbanmove.identity.infrastructure.out.persistence.DynamoUserReader;
import com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionItems;
import com.urbanmove.identity.infrastructure.out.persistence.writing.DynamoSeedUserWriter;
import com.urbanmove.identity.infrastructure.out.persistence.writing.DynamoUserDeletionWriter;
import com.urbanmove.identity.infrastructure.out.persistence.writing.DynamoUserRegistrationWriter;
import com.urbanmove.identity.infrastructure.out.persistence.writing.DynamoUserRolesWriter;
import java.time.Clock;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Adaptadores sobre la tabla del servicio. */
record Persistence(
        DynamoUserReader reader,
        DynamoUserRegistrationWriter registrationWriter,
        DynamoUserRolesWriter rolesWriter,
        DynamoUserDeletionWriter deletionWriter,
        DynamoSeedUserWriter seedWriter,
        DynamoIdempotencyStore idempotency,
        SnsOutboxPublisher outbox,
        OutboxRelay relay) {

    static Persistence of(AwsConfig config, AwsResources aws, ObjectMapper json, Clock clock) {
        DynamoDbClient dynamo = aws.dynamo();
        String table = config.dynamoTable();
        TransactionItems items = new TransactionItems(table, new EventEnvelopes(json), clock);
        DynamoUserReader reader = new DynamoUserReader(dynamo, table);
        OutboxStore outboxStore = new OutboxStore(dynamo, table);
        SnsOutboxPublisher outbox = new SnsOutboxPublisher(outboxStore, aws.sns(), config.eventsTopicArn());
        return new Persistence(
                reader,
                new DynamoUserRegistrationWriter(dynamo, items),
                new DynamoUserRolesWriter(dynamo, table, items, reader::exists),
                new DynamoUserDeletionWriter(dynamo, items, reader::exists),
                new DynamoSeedUserWriter(dynamo, items),
                new DynamoIdempotencyStore(dynamo, table),
                outbox,
                new OutboxRelay(outboxStore, outbox));
    }
}
