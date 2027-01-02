package com.urbanmove.identity.infrastructure.out.persistence;

import com.urbanmove.identity.architecture.model.account.UserId;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** Claves, índices y atributos de la tabla DynamoDB `urbanmove-identity`. */
public final class IdentityTable {

    public static final String TABLE_NAME = "urbanmove-identity";
    public static final String PK = "pk";
    public static final String GSI1 = "gsi1";
    public static final String GSI1_PK = "gsi1pk";
    public static final String GSI1_SK = "gsi1sk";
    public static final String EXPIRES_AT = "expiresAt";

    public static final String STATUS_ACTIVE = "STATUS#ACTIVE";
    public static final String STATUS_DELETED = "STATUS#DELETED";
    public static final String OUTBOX_PARTITION = "OUTBOX";
    public static final String ACTIVE_ADMINS_KEY = "META#ACTIVE_ADMINS";
    public static final String ACTIVE_ADMIN_COUNT = "activeAdminCount";

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private IdentityTable() {
    }

    public static String timestamp(Instant instant) {
        return TIMESTAMP.format(instant);
    }

    public static String userKey(String userId) {
        return "USER#" + userId;
    }

    public static String emailKey(String email) {
        return "EMAIL#" + email;
    }

    public static String idempotencyKey(String key) {
        return "IDEMPOTENCY#" + key;
    }

    public static String outboxKey(String eventId) {
        return "OUTBOX#" + eventId;
    }

    public static String userSortKey(Instant createdAt, UserId userId) {
        return timestamp(createdAt) + "#" + userId.value();
    }
}
