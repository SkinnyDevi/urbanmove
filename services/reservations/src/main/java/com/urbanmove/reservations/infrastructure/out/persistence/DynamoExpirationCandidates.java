package com.urbanmove.reservations.infrastructure.out.persistence;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.ACTIVE_EXPIRATIONS_PARTITION;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.s;

import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationCandidates;
import com.urbanmove.reservations.infrastructure.aws.AwsClients;
import com.urbanmove.reservations.infrastructure.out.persistence.item.ReservationItems;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;

/** Adaptador DynamoDB que busca en `gsi1`, con el plazo corto del barrido, las reservas `ACTIVE` ya vencidas. */
public final class DynamoExpirationCandidates implements ExpirationCandidates {

    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoExpirationCandidates(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
    }

    @Override
    public CandidatePage findExpiredActiveCandidates(
            Instant upToInclusive, int pageLimit, Optional<String> continuationToken) {
        QueryRequest.Builder request = QueryRequest.builder()
                .tableName(table)
                .indexName(GSI1)
                .keyConditionExpression(GSI1_PK + " = :active AND " + GSI1_SK + " <= :upper")
                .expressionAttributeValues(Map.of(
                        ":active", s(ACTIVE_EXPIRATIONS_PARTITION),
                        ":upper", s(ReservationsTable.activeExpirationUpperBound(upToInclusive))))
                .limit(pageLimit)
                .overrideConfiguration(c -> c.apiCallTimeout(AwsClients.SWEEP_QUERY_TIMEOUT)
                        .apiCallAttemptTimeout(AwsClients.SWEEP_QUERY_TIMEOUT));
        continuationToken.flatMap(DynamoExpirationCandidates::startKeyAfter).ifPresent(request::exclusiveStartKey);

        QueryResponse response = dynamo.query(request.build());
        Optional<String> nextToken =
                Optional.ofNullable(response.lastEvaluatedKey().get(GSI1_SK)).map(AttributeValue::s);
        return new CandidatePage(activeAmong(response.items()), nextToken);
    }

    /** El testigo es el `gsi1sk` del último candidato leído; si está mal formado se empieza desde el principio. */
    private static Optional<Map<String, AttributeValue>> startKeyAfter(String gsi1sk) {
        int separator = gsi1sk.indexOf('#');
        if (separator <= 0 || separator + 1 >= gsi1sk.length()) {
            return Optional.empty();
        }
        return Optional.of(Map.of(
                PK, s(ReservationsTable.reservationKey(gsi1sk.substring(separator + 1))),
                GSI1_PK, s(ACTIVE_EXPIRATIONS_PARTITION),
                GSI1_SK, s(gsi1sk)));
    }

    private static List<ActiveReservation> activeAmong(List<Map<String, AttributeValue>> items) {
        List<ActiveReservation> active = new ArrayList<>();
        for (Map<String, AttributeValue> item : items) {
            if (ReservationItems.fromItem(item) instanceof ActiveReservation candidate) {
                active.add(candidate);
            }
        }
        return active;
    }
}
