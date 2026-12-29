package com.urbanmove.incidents.infrastructure.config;

import com.urbanmove.incidents.infrastructure.aws.AwsClients;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Conexiones con la base de datos y con los demás servicios, que comparten todos los adaptadores. */
record Connections(TimedHttpClient http, DynamoDbClient dynamo) implements AutoCloseable {

    static Connections open(ServiceConfig config) {
        return new Connections(
                new TimedHttpClient(TimedHttpClient.MAX_TIMEOUT),
                new AwsClients(config.awsRegion(), config.awsEndpoint()).dynamoDb());
    }

    @Override
    public void close() {
        http.close();
        dynamo.close();
    }
}
