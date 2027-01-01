package com.urbanmove.reservations.infrastructure.config;

import com.urbanmove.reservations.infrastructure.aws.AwsClients;
import java.util.Optional;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;

/** Clientes de AWS del servicio; el consumidor de SQS lleva transporte propio porque su sondeo es largo. */
record AwsResources(DynamoDbClient dynamo, SnsClient sns, SqsClient sqsHealth, SqsClient sqsConsumer) {

    static AwsResources open(ServiceConfig config, OpenedResources resources) {
        String region = config.awsRegion();
        Optional<String> endpoint = config.endpoint();
        int waitSeconds = config.sqsWaitSeconds();
        SdkHttpClient http = resources.register(AwsClients.httpClient());
        SdkHttpClient longPollingHttp = resources.register(AwsClients.longPollingHttpClient(waitSeconds));
        return new AwsResources(
                resources.register(AwsClients.dynamoDb(region, endpoint, http)),
                resources.register(AwsClients.sns(region, endpoint, http)),
                resources.register(AwsClients.sqsHealth(region, endpoint, http)),
                resources.register(AwsClients.sqsConsumer(region, endpoint, longPollingHttp, waitSeconds)));
    }
}
