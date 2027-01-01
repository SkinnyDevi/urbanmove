package com.urbanmove.reservations.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.reservations.infrastructure.out.events.SnsOutboxPublisher;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoExpirationCandidates;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoExpirationWriter;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoIdempotencyStore;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoProcessedEvents;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoReservationReader;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoReservationWriter;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoRideEventWriter;
import com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionItems;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Adaptadores sobre la tabla del servicio. */
record Persistence(
        DynamoReservationReader reader,
        DynamoReservationWriter writer,
        DynamoExpirationCandidates candidates,
        DynamoExpirationWriter expirations,
        DynamoRideEventWriter rideEvents,
        DynamoIdempotencyStore idempotency,
        DynamoProcessedEvents processedEvents,
        SnsOutboxPublisher outbox) {

    static Persistence of(ServiceConfig config, AwsResources aws, ObjectMapper json) {
        DynamoDbClient dynamo = aws.dynamo();
        String table = config.dynamoTable();
        TransactionItems items = new TransactionItems(table, new EventEnvelopes(json));
        return new Persistence(
                new DynamoReservationReader(dynamo, table, config.listHistoryDays()),
                new DynamoReservationWriter(dynamo, table, items),
                new DynamoExpirationCandidates(dynamo, table),
                new DynamoExpirationWriter(dynamo, table, items),
                new DynamoRideEventWriter(dynamo, table, items),
                new DynamoIdempotencyStore(dynamo, table),
                new DynamoProcessedEvents(dynamo, table),
                new SnsOutboxPublisher(dynamo, aws.sns(), table, config.eventsTopicArn()));
    }
}
