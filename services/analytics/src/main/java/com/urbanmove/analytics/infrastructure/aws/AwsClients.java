package com.urbanmove.analytics.infrastructure.aws;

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

/** Clientes AWS SDK v2 para DynamoDB con timeouts explícitos sobre UrlConnectionHttpClient. */
public final class AwsClients {

    public static final Duration ATTEMPT_TIMEOUT = Duration.ofSeconds(2);
    public static final Duration CALL_TIMEOUT = Duration.ofSeconds(3);

    private AwsClients() {
    }

    public static DynamoDbClient dynamoDb(
            String awsRegion, Optional<String> endpointUrl, SdkHttpClient httpClient) {
        Objects.requireNonNull(httpClient, "httpClient");
        return configure(DynamoDbClient.builder(), awsRegion, endpointUrl, ATTEMPT_TIMEOUT, CALL_TIMEOUT)
                .httpClient(httpClient)
                .build();
    }

    public static SdkHttpClient httpClient() {
        return UrlConnectionHttpClient.builder()
                .connectionTimeout(ATTEMPT_TIMEOUT)
                .socketTimeout(CALL_TIMEOUT)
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
