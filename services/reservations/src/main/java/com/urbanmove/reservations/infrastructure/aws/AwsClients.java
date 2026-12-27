package com.urbanmove.reservations.infrastructure.aws;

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
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;

/** Factoría de clientes AWS SDK v2 (DynamoDB, SNS y SQS) con timeouts explícitos y cliente HTTP ligero. */
public final class AwsClients {

    public static final Duration ATTEMPT_TIMEOUT = Duration.ofSeconds(2);
    public static final Duration CALL_TIMEOUT = Duration.ofSeconds(3);
    public static final Duration SWEEP_QUERY_TIMEOUT = Duration.ofMillis(400);
    public static final Duration SWEEP_TX_TIMEOUT = Duration.ofMillis(500);
    public static final Duration SWEEP_QUARANTINE_TIMEOUT = Duration.ofMillis(300);
    public static final Duration SWEEP_DISPATCH_CALL_TIMEOUT = Duration.ofMillis(100);
    public static final Duration SWEEP_DISPATCH_TIMEOUT = SWEEP_DISPATCH_CALL_TIMEOUT.multipliedBy(3);

    private AwsClients() {
    }

    public static SdkHttpClient httpClient() {
        return httpClient(CALL_TIMEOUT);
    }

    public static SdkHttpClient longPollingHttpClient(int waitSeconds) {
        if (waitSeconds < 0 || waitSeconds > 20) {
            throw new IllegalArgumentException("waitSeconds must be between 0 and 20");
        }
        return httpClient(Duration.ofSeconds(waitSeconds + 5L));
    }

    public static SdkHttpClient httpClient(Duration readTimeout) {
        Objects.requireNonNull(readTimeout, "readTimeout");
        return UrlConnectionHttpClient.builder()
                .connectionTimeout(ATTEMPT_TIMEOUT)
                .socketTimeout(readTimeout)
                .build();
    }

    public static DynamoDbClient dynamoDb(
            String awsRegion, Optional<String> endpointUrl, SdkHttpClient httpClient) {
        Objects.requireNonNull(httpClient, "httpClient");
        return configure(DynamoDbClient.builder(), awsRegion, endpointUrl, ATTEMPT_TIMEOUT, CALL_TIMEOUT)
                .httpClient(httpClient)
                .build();
    }

    public static SnsClient sns(
            String awsRegion, Optional<String> endpointUrl, SdkHttpClient httpClient) {
        Objects.requireNonNull(httpClient, "httpClient");
        return configure(SnsClient.builder(), awsRegion, endpointUrl, ATTEMPT_TIMEOUT, CALL_TIMEOUT)
                .httpClient(httpClient)
                .build();
    }

    public static SqsClient sqsHealth(
            String awsRegion, Optional<String> endpointUrl, SdkHttpClient httpClient) {
        Objects.requireNonNull(httpClient, "httpClient");
        return configure(SqsClient.builder(), awsRegion, endpointUrl, ATTEMPT_TIMEOUT, CALL_TIMEOUT)
                .httpClient(httpClient)
                .build();
    }

    public static SqsClient sqsConsumer(
            String awsRegion, Optional<String> endpointUrl, SdkHttpClient httpClient, int waitSeconds) {
        Objects.requireNonNull(httpClient, "httpClient");
        if (waitSeconds < 0 || waitSeconds > 20) {
            throw new IllegalArgumentException("waitSeconds must be between 0 and 20");
        }
        Duration pollTimeout = Duration.ofSeconds(waitSeconds + 5L);
        return configure(SqsClient.builder(), awsRegion, endpointUrl, pollTimeout, pollTimeout)
                .httpClient(httpClient)
                .build();
    }

    private static <B extends AwsClientBuilder<B, ?>> B configure(
            B builder,
            String awsRegion,
            Optional<String> endpointUrl,
            Duration attemptTimeout,
            Duration callTimeout) {
        Objects.requireNonNull(awsRegion, "awsRegion");
        Objects.requireNonNull(endpointUrl, "endpointUrl");
        builder.region(Region.of(awsRegion))
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .apiCallAttemptTimeout(attemptTimeout)
                        .apiCallTimeout(callTimeout)
                        .build());
        endpointUrl.ifPresent(endpoint -> builder.endpointOverride(URI.create(endpoint)));
        return builder;
    }
}
