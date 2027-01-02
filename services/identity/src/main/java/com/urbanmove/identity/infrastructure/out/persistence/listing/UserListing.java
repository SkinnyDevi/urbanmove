package com.urbanmove.identity.infrastructure.out.persistence.listing;

import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1_PK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1_SK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.STATUS_ACTIVE;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.STATUS_DELETED;
import static com.urbanmove.identity.infrastructure.out.persistence.item.AttributeValues.s;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.account.PageRequest;
import com.urbanmove.identity.architecture.model.account.UserFilter;
import com.urbanmove.identity.architecture.ports.in.administration.ListUsers;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.infrastructure.out.persistence.item.UserItems;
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

/** Listado paginado de cuentas, de la más antigua a la más reciente, sobre las particiones de estado de `gsi1`. */
public final class UserListing {

    private final DynamoDbClient dynamo;
    private final String table;

    public UserListing(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
    }

    public UserReader.ListOutcome list(UserFilter filter, PageRequest page) {
        Optional<String> after = page.cursor().flatMap(UserCursor::tryDecode);
        if (page.cursor().isPresent() && after.isEmpty()) {
            return new UserReader.ListOutcome.InvalidCursor();
        }
        // Una cuenta más de las que caben, para saber si hay otra página.
        int wanted = page.limit() + 1;
        List<Map<String, AttributeValue>> found = new ArrayList<>();
        for (String partition : partitionsFor(filter.state())) {
            found.addAll(fetch(queryOn(partition, filter.role(), after, wanted), wanted));
        }
        found.sort(Comparator.comparing(UserListing::sortKey));
        return new UserReader.ListOutcome.Listed(pageOf(found, page.limit()));
    }

    private static List<String> partitionsFor(Optional<UserFilter.State> state) {
        return state.map(wanted -> switch (wanted) {
            case ACTIVE -> List.of(STATUS_ACTIVE);
            case DELETED -> List.of(STATUS_DELETED);
        }).orElse(List.of(STATUS_ACTIVE, STATUS_DELETED));
    }

    private QueryRequest queryOn(String partition, Optional<Role> role, Optional<String> after, int wanted) {
        QueryRequest.Builder request = QueryRequest.builder().tableName(table).indexName(GSI1).limit(wanted);
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":status", s(partition));
        String keyCondition = GSI1_PK + " = :status";
        if (after.isPresent()) {
            keyCondition += " AND " + GSI1_SK + " > :after";
            values.put(":after", s(after.get()));
        }
        if (role.isPresent()) {
            request.filterExpression("contains(#roles, :role)").expressionAttributeNames(Map.of("#roles", "roles"));
            values.put(":role", s(role.get().value()));
        }
        return request.keyConditionExpression(keyCondition).expressionAttributeValues(values).build();
    }

    /** El filtro por rol se aplica después de `limit`: una lectura puede traer menos cuentas de las pedidas. */
    private List<Map<String, AttributeValue>> fetch(QueryRequest query, int wanted) {
        List<Map<String, AttributeValue>> collected = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            QueryResponse response = dynamo.query(query.toBuilder().exclusiveStartKey(startKey).build());
            collected.addAll(response.items());
            startKey = response.lastEvaluatedKey();
        } while (!startKey.isEmpty() && collected.size() < wanted);
        return collected.size() > wanted ? collected.subList(0, wanted) : collected;
    }

    private static ListUsers.Page pageOf(List<Map<String, AttributeValue>> found, int limit) {
        boolean hasMore = found.size() > limit;
        List<Map<String, AttributeValue>> items = hasMore ? found.subList(0, limit) : found;
        return new ListUsers.Page(
                items.stream().map(UserItems::fromItem).toList(),
                hasMore ? Optional.of(UserCursor.encode(sortKey(items.getLast()))) : Optional.empty());
    }

    private static String sortKey(Map<String, AttributeValue> item) {
        return item.get(GSI1_SK).s();
    }
}
