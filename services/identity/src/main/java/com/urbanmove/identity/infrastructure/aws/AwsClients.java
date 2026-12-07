package com.urbanmove.identity.infrastructure.aws;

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

/** Factoría de clientes AWS SDK v2 (DynamoDB y SNS) con timeouts explícitos y cliente HTTP ligero. */
public final class AwsClients {

    public static final Duration ATTEMPT_TIMEOUT = Duration.ofSeconds(2);
    public static final Duration CALL_TIMEOUT = Duration.ofSeconds(3);

    private AwsClients() {
    }

    public static SdkHttpClient httpClient() {
        return UrlConnectionHttpClient.builder()
                .connectionTimeout(ATTEMPT_TIMEOUT)
                .socketTimeout(CALL_TIMEOUT)
                .build();
    }

    public static DynamoDbClient dynamoDb(
            String awsRegion, Optional<String> endpointUrl, SdkHttpClient httpClient) {
        Objects.requireNonNull(awsRegion, "awsRegion");
        Objects.requireNonNull(endpointUrl, "endpointUrl");
        Objects.requireNonNull(httpClient, "httpClient");
        return configure(DynamoDbClient.builder(), awsRegion, endpointUrl).httpClient(httpClient).build();
    }

    public static SnsClient sns(
            String awsRegion, Optional<String> endpointUrl, SdkHttpClient httpClient) {
        Objects.requireNonNull(awsRegion, "awsRegion");
        Objects.requireNonNull(endpointUrl, "endpointUrl");
        Objects.requireNonNull(httpClient, "httpClient");
        return configure(SnsClient.builder(), awsRegion, endpointUrl).httpClient(httpClient).build();
    }

    private static <B extends AwsClientBuilder<B, ?>> B configure(
            B builder, String awsRegion, Optional<String> endpointUrl) {
        builder.region(Region.of(awsRegion))
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .apiCallAttemptTimeout(ATTEMPT_TIMEOUT)
                        .apiCallTimeout(CALL_TIMEOUT)
                        .build());
        endpointUrl.ifPresent(endpoint -> builder.endpointOverride(URI.create(endpoint)));
        return builder;
    }
}
