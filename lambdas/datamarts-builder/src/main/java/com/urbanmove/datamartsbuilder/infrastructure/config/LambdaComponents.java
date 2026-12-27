package com.urbanmove.datamartsbuilder.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;

import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.s3.S3Client;

import java.util.Objects;

import com.urbanmove.datamartsbuilder.architecture.ports.in.build.BuildDataMarts;
import com.urbanmove.datamartsbuilder.architecture.usecases.build.BuildDataMartsUseCase;
import com.urbanmove.datamartsbuilder.infrastructure.aws.AwsClients;
import com.urbanmove.datamartsbuilder.infrastructure.in.lambda.DatamartsBuilderHandler;
import com.urbanmove.datamartsbuilder.infrastructure.out.datalake.S3CuratedMartWriter;
import com.urbanmove.datamartsbuilder.infrastructure.out.datalake.S3TrustedEventSource;
import com.urbanmove.datamartsbuilder.infrastructure.out.projection.DynamoAnalyticsMartStore;
import com.urbanmove.datamartsbuilder.infrastructure.out.projection.DynamoBuilderStateStore;
import com.urbanmove.datamartsbuilder.infrastructure.out.projection.DynamoProcessedEventStore;

/** Composición manual (sin framework DI) de adaptadores y casos de uso de datamarts-builder. */
public final class LambdaComponents implements AutoCloseable {

    private final SdkHttpClient httpClient;
    private final S3Client s3Client;
    private final DynamoDbClient dynamoDbClient;
    private final DatamartsBuilderHandler handler;

    private LambdaComponents(
            SdkHttpClient httpClient,
            S3Client s3Client,
            DynamoDbClient dynamoDbClient,
            DatamartsBuilderHandler handler) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.s3Client = Objects.requireNonNull(s3Client, "s3Client");
        this.dynamoDbClient = Objects.requireNonNull(dynamoDbClient, "dynamoDbClient");
        this.handler = Objects.requireNonNull(handler, "handler");
    }

    public static LambdaComponents create(LambdaConfig config) {
        Objects.requireNonNull(config, "config");
        SdkHttpClient http = AwsClients.httpClient(config.attemptTimeout(), config.callTimeout());
        S3Client s3 = AwsClients.s3(
                config.awsRegion(),
                config.awsEndpoint(),
                config.attemptTimeout(),
                config.callTimeout(),
                http);
        DynamoDbClient dynamoDb = AwsClients.dynamoDb(
                config.awsRegion(),
                config.awsEndpoint(),
                config.attemptTimeout(),
                config.callTimeout(),
                http);

        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        var eventSource = new S3TrustedEventSource(s3, config.datalakeBucket(), json);
        var martWriter = new S3CuratedMartWriter(s3, config.datalakeBucket(), json);
        var martStore = new DynamoAnalyticsMartStore(dynamoDb, config.analyticsTable());
        var stateStore = new DynamoBuilderStateStore(dynamoDb, config.analyticsTable());
        var processedEventStore = new DynamoProcessedEventStore(
                dynamoDb, config.analyticsTable(), config.dedupTtlDays());

        BuildDataMarts buildDataMarts = new BuildDataMartsUseCase(
                eventSource, martWriter, martStore, stateStore, processedEventStore);
        DatamartsBuilderHandler handler = new DatamartsBuilderHandler(buildDataMarts, config.safetyMargin(), json);
        return new LambdaComponents(http, s3, dynamoDb, handler);
    }

    public DatamartsBuilderHandler handler() {
        return handler;
    }

    @Override
    public void close() {
        s3Client.close();
        dynamoDbClient.close();
        httpClient.close();
    }
}
