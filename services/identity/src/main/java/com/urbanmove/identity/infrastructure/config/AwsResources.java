package com.urbanmove.identity.infrastructure.config;

import com.urbanmove.identity.infrastructure.aws.AwsClients;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sns.SnsClient;

/** Clientes de AWS del servicio, que comparten transporte HTTP. */
record AwsResources(DynamoDbClient dynamo, SnsClient sns) {

    static AwsResources open(ServiceConfig config, OpenedResources resources) {
        SdkHttpClient http = resources.register(AwsClients.httpClient());
        return new AwsResources(
                resources.register(AwsClients.dynamoDb(config.awsRegion(), config.endpoint(), http)),
                resources.register(AwsClients.sns(config.awsRegion(), config.endpoint(), http)));
    }
}
