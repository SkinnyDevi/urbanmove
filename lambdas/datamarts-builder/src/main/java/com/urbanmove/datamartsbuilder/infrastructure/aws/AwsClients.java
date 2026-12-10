package com.urbanmove.datamartsbuilder.infrastructure.aws;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

/**
 * Factoría de clientes AWS SDK v2 con timeouts explícitos y path-style para LocalStack.
 */
public final class AwsClients {

    private AwsClients() {
    }

    public static SdkHttpClient httpClient(Duration attemptTimeout, Duration callTimeout) {
        Objects.requireNonNull(attemptTimeout, "attemptTimeout");
        Objects.requireNonNull(callTimeout, "callTimeout");
        return UrlConnectionHttpClient.builder()
                .connectionTimeout(attemptTimeout)
                .socketTimeout(callTimeout)
                .build();
    }

    public static S3Client s3(
            String awsRegion,
            Optional<URI> awsEndpoint,
            Duration attemptTimeout,
            Duration callTimeout,
            SdkHttpClient httpClient) {
        Objects.requireNonNull(httpClient, "httpClient");
        var builder = configure(
                        S3Client.builder(), awsRegion, awsEndpoint, attemptTimeout, callTimeout)
                .httpClient(httpClient);
        if (awsEndpoint.isPresent()) {
            builder.serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build());
        }
        return builder.build();
    }

    public static DynamoDbClient dynamoDb(
            String awsRegion,
            Optional<URI> awsEndpoint,
            Duration attemptTimeout,
            Duration callTimeout,
            SdkHttpClient httpClient) {
        Objects.requireNonNull(httpClient, "httpClient");
        return configure(
                        DynamoDbClient.builder(), awsRegion, awsEndpoint, attemptTimeout, callTimeout)
                .httpClient(httpClient)
                .build();
    }

    private static <B extends AwsClientBuilder<B, ?>> B configure(
            B builder,
            String awsRegion,
            Optional<URI> awsEndpoint,
            Duration attemptTimeout,
            Duration callTimeout) {
        Objects.requireNonNull(awsRegion, "awsRegion");
        Objects.requireNonNull(awsEndpoint, "awsEndpoint");
        Objects.requireNonNull(attemptTimeout, "attemptTimeout");
        Objects.requireNonNull(callTimeout, "callTimeout");
        builder.region(Region.of(awsRegion))
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .apiCallAttemptTimeout(attemptTimeout)
                        .apiCallTimeout(callTimeout)
                        .build());
        awsEndpoint.ifPresent(builder::endpointOverride);
        return builder;
    }
}
