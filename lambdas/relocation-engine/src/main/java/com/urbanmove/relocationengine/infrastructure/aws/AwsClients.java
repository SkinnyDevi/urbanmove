package com.urbanmove.relocationengine.infrastructure.aws;

import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.retry.RetryMode;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sns.SnsClient;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/** Factory for AWS SDK v2 clients with explicit timeouts and standard retries (AGENTS.md §6.4). */
public final class AwsClients {

    private AwsClients() {
    }

    /** Builds a shared {@link UrlConnectionHttpClient} bounded by attempt and call timeouts. */
    public static SdkHttpClient httpClient(Duration attemptTimeout, Duration callTimeout) {
        Objects.requireNonNull(attemptTimeout, "attemptTimeout");
        Objects.requireNonNull(callTimeout, "callTimeout");
        return UrlConnectionHttpClient.builder()
                .connectionTimeout(attemptTimeout)
                .socketTimeout(callTimeout)
                .build();
    }

    /** Builds a configured {@link DynamoDbClient} with optional LocalStack endpoint override. */
    public static DynamoDbClient dynamoDb(
            String awsRegion,
            Optional<URI> awsEndpoint,
            Duration attemptTimeout,
            Duration callTimeout,
            SdkHttpClient httpClient) {
        Objects.requireNonNull(httpClient, "httpClient");
        return configure(DynamoDbClient.builder(), awsRegion, awsEndpoint, attemptTimeout, callTimeout)
                .httpClient(httpClient)
                .build();
    }

    /** Builds a configured {@link SnsClient} with optional LocalStack endpoint override. */
    public static SnsClient sns(
            String awsRegion,
            Optional<URI> awsEndpoint,
            Duration attemptTimeout,
            Duration callTimeout,
            SdkHttpClient httpClient) {
        Objects.requireNonNull(httpClient, "httpClient");
        return configure(SnsClient.builder(), awsRegion, awsEndpoint, attemptTimeout, callTimeout)
                .httpClient(httpClient)
                .build();
    }

    private static <BuilderType extends AwsClientBuilder<BuilderType, ?>> BuilderType configure(
            BuilderType builder,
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
                        .retryStrategy(RetryMode.STANDARD)
                        .build());
        awsEndpoint.ifPresent(builder::endpointOverride);
        return builder;
    }
}
