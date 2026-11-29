package com.urbanmove.analyticsingestion.infrastructure.aws;

import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

import com.urbanmove.analyticsingestion.infrastructure.LambdaConfig;

/** Factoría de clientes AWS SDK v2 con timeouts explícitos y path-style para LocalStack. */
public final class AwsClients {
    private AwsClients() {
    }

    public static SdkHttpClient httpClient(LambdaConfig config) {
        return UrlConnectionHttpClient.builder()
                .connectionTimeout(config.attemptTimeout())
                .socketTimeout(config.callTimeout())
                .build();
    }

    public static S3Client s3(LambdaConfig config, SdkHttpClient http) {
        var builder = configure(S3Client.builder(), config).httpClient(http);
        if (config.awsEndpoint().isPresent()) {
            builder.serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build());
        }
        return builder.build();
    }

    public static DynamoDbClient dynamoDb(LambdaConfig config, SdkHttpClient http) {
        return configure(DynamoDbClient.builder(), config).httpClient(http).build();
    }

    private static <B extends AwsClientBuilder<B, ?>> B configure(B builder, LambdaConfig config) {
        builder.region(Region.of(config.awsRegion()))
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .apiCallAttemptTimeout(config.attemptTimeout())
                        .apiCallTimeout(config.callTimeout())
                        .build());
        config.awsEndpoint().ifPresent(builder::endpointOverride);
        return builder;
    }
}
