package com.urbanmove.identity.infrastructure.out.persistence.item;

import java.time.Instant;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Creación y lectura de atributos DynamoDB; leer uno obligatorio que falta es un ítem corrupto. */
public final class AttributeValues {

    private AttributeValues() {
    }

    public static AttributeValue s(String value) {
        return AttributeValue.fromS(value);
    }

    public static AttributeValue n(long value) {
        return AttributeValue.fromN(Long.toString(value));
    }

    public static String requiredString(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.s() == null) {
            throw new IllegalStateException("Missing string attribute '" + name + "' in DynamoDB item");
        }
        return value.s();
    }

    static long requiredLong(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.n() == null) {
            throw new IllegalStateException("Missing number attribute '" + name + "' in DynamoDB item");
        }
        return Long.parseLong(value.n());
    }

    static Instant requiredInstant(Map<String, AttributeValue> item, String name) {
        return Instant.parse(requiredString(item, name));
    }
}
