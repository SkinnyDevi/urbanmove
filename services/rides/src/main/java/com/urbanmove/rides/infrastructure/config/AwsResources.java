package com.urbanmove.rides.infrastructure.config;

import com.urbanmove.rides.infrastructure.aws.AwsClients;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sns.SnsClient;

/** Clientes de AWS del servicio, que comparten transporte y se cierran juntos. */
record AwsResources(SdkHttpClient http, DynamoDbClient dynamo, SnsClient sns) implements AutoCloseable {

    static AwsResources open(ServiceConfig config) {
        SdkHttpClient http = AwsClients.httpClient();
        return new AwsResources(
                http,
                AwsClients.dynamoDb(config.awsRegion(), config.endpoint(), http),
                AwsClients.sns(config.awsRegion(), config.endpoint(), http));
    }

    @Override
    public void close() {
        sns.close();
        dynamo.close();
        http.close();
    }
}
