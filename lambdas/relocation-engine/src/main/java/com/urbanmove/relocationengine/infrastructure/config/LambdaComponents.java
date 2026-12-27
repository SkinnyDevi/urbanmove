package com.urbanmove.relocationengine.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.relocationengine.architecture.model.common.RelocationStrategyType;
import com.urbanmove.relocationengine.architecture.ports.in.evaluation.EvaluateDemandHotspots;
import com.urbanmove.relocationengine.architecture.usecases.evaluation.EvaluateDemandHotspotsUseCase;
import com.urbanmove.relocationengine.architecture.usecases.evaluation.RelocationDecisionStrategy;
import com.urbanmove.relocationengine.architecture.usecases.evaluation.ThresholdRuleRelocationStrategy;
import com.urbanmove.relocationengine.infrastructure.aws.AwsClients;
import com.urbanmove.relocationengine.infrastructure.in.lambda.RelocationEngineHandler;
import com.urbanmove.relocationengine.infrastructure.out.demand.DynamoDemandMartReader;
import com.urbanmove.relocationengine.infrastructure.out.events.EventEnvelopeSerializer;
import com.urbanmove.relocationengine.infrastructure.out.events.SnsHotspotEventPublisher;
import com.urbanmove.relocationengine.infrastructure.out.idempotency.DynamoEmittedHotspotStore;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sns.SnsClient;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/** Manual dependency wiring for {@code relocation-engine} (no DI framework, ADR-003/ADR-008). */
public final class LambdaComponents implements AutoCloseable {

    private final SdkHttpClient httpClient;
    private final DynamoDbClient dynamoDbClient;
    private final SnsClient snsClient;
    private final RelocationEngineHandler handler;

    private LambdaComponents(
            SdkHttpClient httpClient,
            DynamoDbClient dynamoDbClient,
            SnsClient snsClient,
            RelocationEngineHandler handler) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.dynamoDbClient = Objects.requireNonNull(dynamoDbClient, "dynamoDbClient");
        this.snsClient = Objects.requireNonNull(snsClient, "snsClient");
        this.handler = Objects.requireNonNull(handler, "handler");
    }

    /** Creates AWS clients, adapters, strategy, use case, and Lambda handler from config. */
    public static LambdaComponents create(LambdaConfig config) {
        Objects.requireNonNull(config, "config");
        SdkHttpClient httpClient = AwsClients.httpClient(config.attemptTimeout(), config.callTimeout());
        DynamoDbClient dynamoDbClient = AwsClients.dynamoDb(
                config.awsRegion(), config.awsEndpoint(), config.attemptTimeout(), config.callTimeout(), httpClient);
        SnsClient snsClient = AwsClients.sns(
                config.awsRegion(), config.awsEndpoint(), config.attemptTimeout(), config.callTimeout(), httpClient);

        Clock utcClock = Clock.systemUTC();
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        DynamoDemandMartReader demandMartReader = new DynamoDemandMartReader(
                dynamoDbClient,
                config.analyticsTable(),
                config.targetAvailableVehicles(),
                config.surplusReserve());
        DynamoEmittedHotspotStore emittedHotspotStore = new DynamoEmittedHotspotStore(
                dynamoDbClient, config.analyticsTable(), config.dedupTtlDays(), utcClock);
        EventEnvelopeSerializer serializer = new EventEnvelopeSerializer(objectMapper);
        SnsHotspotEventPublisher eventPublisher =
                new SnsHotspotEventPublisher(snsClient, config.eventsTopicArn(), serializer);

        RelocationDecisionStrategy decisionStrategy = resolveStrategy(config.relocationStrategy());
        EvaluateDemandHotspots useCase = new EvaluateDemandHotspotsUseCase(
                demandMartReader,
                decisionStrategy,
                emittedHotspotStore,
                eventPublisher,
                utcClock,
                () -> UUID.randomUUID().toString());
        RelocationEngineHandler handler = new RelocationEngineHandler(useCase);
        return new LambdaComponents(httpClient, dynamoDbClient, snsClient, handler);
    }

    private static RelocationDecisionStrategy resolveStrategy(RelocationStrategyType strategyType) {
        return switch (strategyType) {
            case THRESHOLD_RULE -> new ThresholdRuleRelocationStrategy();
            case PREDICTIVE_MODEL -> throw new IllegalStateException(
                    "PREDICTIVE_MODEL strategy is not implemented yet");
        };
    }

    /** Returns the configured primary Lambda handler. */
    public RelocationEngineHandler handler() {
        return handler;
    }

    @Override
    public void close() {
        snsClient.close();
        dynamoDbClient.close();
        httpClient.close();
    }
}
