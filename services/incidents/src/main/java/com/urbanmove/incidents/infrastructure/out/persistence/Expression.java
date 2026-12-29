package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.infrastructure.out.persistence.Item.Attribute;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Condición de DynamoDB con sus nombres y valores; cada atributo aparece como mucho una vez. */
record Expression(String text, Map<String, String> names, Map<String, AttributeValue> values) {

    static final Expression NONE = new Expression("", Map.of(), Map.of());

    Expression {
        names = Map.copyOf(names);
        values = Map.copyOf(values);
    }

    static Expression absent(Attribute attribute) {
        return new Expression("attribute_not_exists(" + name(attribute) + ")", nameOf(attribute), Map.of());
    }

    static Expression equal(Attribute attribute, String text) {
        return comparison(attribute, "=", AttributeValue.fromS(text));
    }

    static Expression equal(Attribute attribute, long number) {
        return comparison(attribute, "=", AttributeValue.fromN(Long.toString(number)));
    }

    static Expression equalIfPresent(Attribute attribute, Optional<String> text) {
        return text.map(wanted -> equal(attribute, wanted)).orElse(NONE);
    }

    static Expression lessThan(Attribute attribute, String text) {
        return comparison(attribute, "<", AttributeValue.fromS(text));
    }

    /** Uno cualquiera de los textos; sin ninguno, no pone condición. */
    static Expression anyOf(Attribute attribute, Collection<String> texts) {
        if (texts.isEmpty()) {
            return NONE;
        }
        Map<String, AttributeValue> values = new HashMap<>();
        List<String> placeholders = new ArrayList<>();
        for (String text : texts) {
            String placeholder = value(attribute) + placeholders.size();
            placeholders.add(placeholder);
            values.put(placeholder, AttributeValue.fromS(text));
        }
        String condition = name(attribute) + " IN (" + String.join(", ", placeholders) + ")";
        return new Expression(condition, nameOf(attribute), values);
    }

    Expression and(Expression other) {
        if (isNone()) {
            return other;
        }
        if (other.isNone()) {
            return this;
        }
        Map<String, String> allNames = new HashMap<>(names);
        allNames.putAll(other.names);
        Map<String, AttributeValue> allValues = new HashMap<>(values);
        allValues.putAll(other.values);
        return new Expression(text + " AND " + other.text, allNames, allValues);
    }

    boolean isNone() {
        return text.isEmpty();
    }

    private static Expression comparison(Attribute attribute, String operator, AttributeValue wanted) {
        String condition = name(attribute) + " " + operator + " " + value(attribute);
        return new Expression(condition, nameOf(attribute), Map.of(value(attribute), wanted));
    }

    private static Map<String, String> nameOf(Attribute attribute) {
        return Map.of(name(attribute), attribute.attributeName());
    }

    private static String name(Attribute attribute) {
        return "#" + attribute.attributeName();
    }

    private static String value(Attribute attribute) {
        return ":" + attribute.attributeName();
    }
}
