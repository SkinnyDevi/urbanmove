package com.urbanmove.reservations.infrastructure.out.persistence.listing;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.ACTIVE_EXPIRATIONS_PARTITION;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI2;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI2_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI2_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI3;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI3_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI3_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.s;

import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable;
import java.time.LocalDate;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

/** Tramo de un índice que recorre el listado, de lo más reciente a lo más antiguo; {@code startKey} puede ser nulo. */
record IndexQuery(
        String index,
        String keyCondition,
        Map<String, AttributeValue> values,
        Map<String, AttributeValue> startKey) {

    /** `gsi2`: todas las reservas de un usuario; {@code before} nulo empieza por la más reciente. */
    static IndexQuery ofUser(UserId userId, String before) {
        AttributeValue user = s(ReservationsTable.userPartition(userId.value()));
        if (before == null) {
            return new IndexQuery(GSI2, GSI2_PK + " = :user", Map.of(":user", user), null);
        }
        return new IndexQuery(
                GSI2,
                GSI2_PK + " = :user AND " + GSI2_SK + " < :before",
                Map.of(":user", user, ":before", s(before)),
                null);
    }

    /** `gsi3`: las reservas creadas un día UTC; {@code before} nulo empieza por la más reciente. */
    static IndexQuery ofDay(LocalDate day, String before) {
        AttributeValue partition = s(ReservationsTable.dailyReservationsPartition(day));
        if (before == null) {
            return new IndexQuery(GSI3, GSI3_PK + " = :day", Map.of(":day", partition), null);
        }
        return new IndexQuery(
                GSI3,
                GSI3_PK + " = :day AND " + GSI3_SK + " < :before",
                Map.of(":day", partition, ":before", s(before)),
                null);
    }

    /** `gsi1`: las reservas activas que caducan después de {@code lowerBound}. */
    static IndexQuery ofActive(String lowerBound, ReservationCursor.ActiveSortKey last) {
        Map<String, AttributeValue> startKey = last == null
                ? null
                : Map.of(
                        PK, s(ReservationsTable.reservationKey(last.reservationId())),
                        GSI1_PK, s(ACTIVE_EXPIRATIONS_PARTITION),
                        GSI1_SK, s(last.value()));
        return new IndexQuery(
                GSI1,
                GSI1_PK + " = :active AND " + GSI1_SK + " > :lower",
                Map.of(":active", s(ACTIVE_EXPIRATIONS_PARTITION), ":lower", s(lowerBound)),
                startKey);
    }

    boolean readsOnlyActive() {
        return GSI1.equals(index);
    }

    QueryRequest request(String table, int limit, Map<String, AttributeValue> exclusiveStartKey) {
        return QueryRequest.builder()
                .tableName(table)
                .indexName(index)
                .keyConditionExpression(keyCondition)
                .expressionAttributeValues(values)
                .scanIndexForward(false)
                .limit(limit)
                .exclusiveStartKey(exclusiveStartKey)
                .build();
    }
}
