package com.urbanmove.identity.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.infrastructure.out.events.EventEnvelopes;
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
        SnsOutboxPublisher outbox) {

    static Persistence of(ServiceConfig config, AwsResources aws, ObjectMapper json, Clock clock) {
        DynamoDbClient dynamo = aws.dynamo();
        String table = config.dynamoTable();
        TransactionItems items = new TransactionItems(table, new EventEnvelopes(json), clock);
        return new Persistence(
                new DynamoUserReader(dynamo, table),
                new DynamoUserRegistrationWriter(dynamo, items),
                new DynamoUserRolesWriter(dynamo, table, items),
                new DynamoUserDeletionWriter(dynamo, table, items),
                new DynamoSeedUserWriter(dynamo, items),
                new DynamoIdempotencyStore(dynamo, table),
                new SnsOutboxPublisher(dynamo, aws.sns(), table, config.eventsTopicArn()));
    }
}
