package com.urbanmove.incidents.infrastructure.out.persistence;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Elemento de la tabla, o parte de él, con acceso tipado a sus atributos. */
record Item(Map<String, AttributeValue> values) {

    static final Item EMPTY = new Item(Map.of());

    Item {
        values = Map.copyOf(values);
    }

    static Item of(ItemKey key) {
        return EMPTY.with(Attribute.PK, key.value());
    }

    Item with(Attribute attribute, String text) {
        return with(attribute, AttributeValue.fromS(text));
    }

    Item with(Attribute attribute, long number) {
        return with(attribute, AttributeValue.fromN(Long.toString(number)));
    }

    /** Guarda el instante con toda su precisión. */
    Item with(Attribute attribute, Instant instant) {
        return with(attribute, instant.toString());
    }

    Item in(IndexPartition partition, String sortKey) {
        return with(partition.index().partitionKey(), partition.value())
                .with(partition.index().sortKey(), sortKey);
    }

    Item and(Item other) {
        Map<String, AttributeValue> merged = new HashMap<>(values);
        merged.putAll(other.values);
        return new Item(merged);
    }

    /** Traduce el elemento; un dato inválido o ausente es una `UnreadableItemException` con su clave. */
    <T> T read(Function<Item, T> translation) {
        try {
            return translation.apply(this);
        } catch (IllegalArgumentException | DateTimeException invalid) {
            throw new UnreadableItemException(new ItemKey(text(Attribute.PK)), invalid);
        }
    }

    boolean hasAny(Attribute... attributes) {
        return Stream.of(attributes).map(Attribute::attributeName).anyMatch(values::containsKey);
    }

    String text(Attribute attribute) {
        return required(attribute, AttributeValue::s);
    }

    long longNumber(Attribute attribute) {
        return Long.parseLong(required(attribute, AttributeValue::n));
    }

    int intNumber(Attribute attribute) {
        return Integer.parseInt(required(attribute, AttributeValue::n));
    }

    Instant instant(Attribute attribute) {
        return Instant.parse(text(attribute));
    }

    private Item with(Attribute attribute, AttributeValue value) {
        return and(new Item(Map.of(attribute.attributeName(), value)));
    }

    private String required(Attribute attribute, Function<AttributeValue, String> content) {
        return Optional.ofNullable(values.get(attribute.attributeName()))
                .map(content)
                .orElseThrow(() -> new IllegalArgumentException(
                        "attribute " + attribute.attributeName() + " is missing or has another type"));
    }
}
