package com.urbanmove.identity.infrastructure.config;

import java.util.Optional;

/** Región, tabla y tópico del servicio; {@code endpoint} solo se indica con LocalStack. */
public record AwsConfig(
        String region, Optional<String> endpoint, String dynamoTable, boolean createTable, String eventsTopicArn) {

    private static final String DEFAULT_REGION = "us-east-1";
    private static final String DEFAULT_DYNAMO_TABLE = "urbanmove-identity";

    public AwsConfig {
        requireText(region, "AWS_REGION");
        requireText(dynamoTable, "DYNAMODB_TABLE");
        requireText(eventsTopicArn, "EVENTS_TOPIC_ARN");
    }

    static AwsConfig from(Environment env) {
        return new AwsConfig(
                env.text("AWS_REGION", DEFAULT_REGION),
                env.optional("AWS_ENDPOINT_URL"),
                env.text("DYNAMODB_TABLE", DEFAULT_DYNAMO_TABLE),
                env.flag("DYNAMODB_CREATE_TABLE"),
                env.required("EVENTS_TOPIC_ARN"));
    }

    private static void requireText(String value, String name) {
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
