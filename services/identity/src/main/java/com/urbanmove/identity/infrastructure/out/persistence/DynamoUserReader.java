package com.urbanmove.identity.infrastructure.out.persistence;

import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.PK;
import static com.urbanmove.identity.infrastructure.out.persistence.item.AttributeValues.s;

import com.urbanmove.identity.architecture.model.account.PageRequest;
import com.urbanmove.identity.architecture.model.account.UserFilter;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.infrastructure.out.persistence.item.UserItems;
import com.urbanmove.identity.infrastructure.out.persistence.listing.UserListing;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB de solo lectura para consultar y listar cuentas de usuario. */
public final class DynamoUserReader implements UserReader {

    private final DynamoDbClient dynamo;
    private final String table;
    private final UserListing listing;

    public DynamoUserReader(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
        this.listing = new UserListing(dynamo, table);
    }

    @Override
    public Lookup<UserAccount> findById(UserId userId) {
        Map<String, AttributeValue> item = load(IdentityTable.userKey(userId.value()));
        return item.isEmpty() ? new Lookup.NotFound<>() : new Lookup.Found<>(UserItems.fromItem(item));
    }

    @Override
    public Lookup<UserAccount> findByEmail(EmailAddress email) {
        AttributeValue owner = load(IdentityTable.emailKey(email.value())).get("userId");
        if (owner == null || owner.s() == null) {
            return new Lookup.NotFound<>();
        }
        return findById(new UserId(owner.s()));
    }

    @Override
    public ListOutcome list(UserFilter filter, PageRequest page) {
        return listing.list(filter, page);
    }

    public boolean exists(UserId userId) {
        return !load(IdentityTable.userKey(userId.value())).isEmpty();
    }

    /** Vacío si la clave no existe. */
    private Map<String, AttributeValue> load(String key) {
        return dynamo.getItem(r -> r.tableName(table).consistentRead(true).key(Map.of(PK, s(key)))).item();
    }
}
