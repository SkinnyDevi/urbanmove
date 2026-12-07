package com.urbanmove.identity.infrastructure.out.persistence;

import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1_PK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1_SK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.PK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.STATUS_ACTIVE;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.STATUS_DELETED;
import static com.urbanmove.identity.infrastructure.out.persistence.UserItems.s;

import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;

/** Adaptador DynamoDB de solo lectura para consultar y listar cuentas de usuario. */
public final class DynamoUserReader implements UserReader {

    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoUserReader(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
    }

    @Override
    public Lookup<UserAccount> findById(UserId userId) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r.tableName(table)
                .consistentRead(true)
                .key(Map.of(PK, s(IdentityTable.userKey(userId.value())))))
                .item();
        if (item == null || item.isEmpty()) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(UserItems.fromItem(item));
    }

    @Override
    public Lookup<UserAccount> findByEmail(EmailAddress email) {
        Map<String, AttributeValue> lock = dynamo.getItem(r -> r.tableName(table)
                .consistentRead(true)
                .key(Map.of(PK, s(IdentityTable.emailKey(email.value())))))
                .item();
        if (lock == null || lock.isEmpty()) {
            return new Lookup.NotFound<>();
        }
        AttributeValue userIdAttr = lock.get("userId");
        if (userIdAttr == null || userIdAttr.s() == null) {
            return new Lookup.NotFound<>();
        }
        return findById(new UserId(userIdAttr.s()));
    }

    @Override
    public ListOutcome list(SearchQuery query) {
        String after = null;
        if (query.cursor().isPresent()) {
            Optional<String> decoded = UserCursor.tryDecode(query.cursor().get());
            if (decoded.isEmpty()) {
                return new ListOutcome.InvalidCursor();
            }
            after = decoded.get();
        }
        List<String> partitions = partitionsFor(query.state());
        int wanted = query.limit() + 1;

        List<Map<String, AttributeValue>> found = new ArrayList<>();
        for (String partition : partitions) {
            found.addAll(queryPartition(partition, query, after, wanted));
        }

        found.sort(Comparator.comparing(item -> item.get(GSI1_SK).s()));
        boolean hasMore = found.size() > query.limit();
        List<Map<String, AttributeValue>> pageItems = hasMore ? found.subList(0, query.limit()) : found;
        Optional<String> nextCursor = hasMore
                ? Optional.of(UserCursor.encode(pageItems.get(pageItems.size() - 1).get(GSI1_SK).s()))
                : Optional.empty();
        return new ListOutcome.Listed(new UserPage(pageItems.stream().map(UserItems::fromItem).toList(), nextCursor));
    }

    private List<Map<String, AttributeValue>> queryPartition(
            String partition, SearchQuery query, String after, int wanted) {
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":status", s(partition));
        String keyCondition = GSI1_PK + " = :status";
        if (after != null) {
            keyCondition += " AND " + GSI1_SK + " > :after";
            values.put(":after", s(after));
        }

        String filterExpression = null;
        Map<String, String> names = new HashMap<>();
        if (query.role().isPresent()) {
            filterExpression = "contains(#roles, :role)";
            names.put("#roles", "roles");
            values.put(":role", s(query.role().get().value()));
        }

        List<Map<String, AttributeValue>> collected = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            QueryRequest.Builder request = QueryRequest.builder()
                    .tableName(table)
                    .indexName(GSI1)
                    .keyConditionExpression(keyCondition)
                    .expressionAttributeValues(values)
                    .limit(wanted)
                    .exclusiveStartKey(startKey);
            if (filterExpression != null) {
                request.filterExpression(filterExpression);
            }
            if (!names.isEmpty()) {
                request.expressionAttributeNames(names);
            }
            QueryResponse response = dynamo.query(request.build());
            collected.addAll(response.items());
            startKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                    ? response.lastEvaluatedKey()
                    : null;
        } while (startKey != null && collected.size() < wanted);

        return collected.size() > wanted ? collected.subList(0, wanted) : collected;
    }

    private static List<String> partitionsFor(Optional<StateFilter> state) {
        if (state.isEmpty()) {
            return List.of(STATUS_ACTIVE, STATUS_DELETED);
        }
        return switch (state.get()) {
            case ACTIVE -> List.of(STATUS_ACTIVE);
            case DELETED -> List.of(STATUS_DELETED);
        };
    }
}
