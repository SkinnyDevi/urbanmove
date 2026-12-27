package com.urbanmove.profiles.infrastructure.out.persistence;

import static com.urbanmove.profiles.infrastructure.out.persistence.ProfileItems.s;
import static com.urbanmove.profiles.infrastructure.out.persistence.ProfilesTable.PK;

import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.ports.out.Lookup;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileReader;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB del puerto ProfileReader con lectura consistente por clave primaria. */
public final class DynamoProfileReader implements ProfileReader {

    private final DynamoDbClient dynamo;
    private final String tableName;

    public DynamoProfileReader(DynamoDbClient dynamo, String tableName) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
    }

    @Override
    public Lookup<Profile> findById(UserId userId) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r
                        .tableName(tableName)
                        .consistentRead(true)
                        .key(Map.of(PK, s(ProfilesTable.profileKey(userId)))))
                .item();
        if (item == null || item.isEmpty()) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(ProfileItems.fromItem(item));
    }
}
