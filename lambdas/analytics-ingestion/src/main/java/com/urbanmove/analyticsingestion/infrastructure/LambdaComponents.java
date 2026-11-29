package com.urbanmove.analyticsingestion.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;

import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.s3.S3Client;

import com.urbanmove.analyticsingestion.application.IngestEventUseCase;
import com.urbanmove.analyticsingestion.domain.DefaultDomainEnricher;
import com.urbanmove.analyticsingestion.domain.Sha256UserRegisteredPseudonymizer;
import com.urbanmove.analyticsingestion.infrastructure.aws.AwsClients;
import com.urbanmove.analyticsingestion.infrastructure.aws.DynamoProcessedEventStore;
import com.urbanmove.analyticsingestion.infrastructure.aws.S3DataLakeWriter;
import com.urbanmove.analyticsingestion.infrastructure.validation.ClasspathAsyncApiValidator;

/** Composición de la Lambda: crea una vez por contenedor los clientes AWS, validador y caso de uso. */
public record LambdaComponents(IngestEventUseCase useCase, Duration safetyMargin) {

    public LambdaComponents {
        Objects.requireNonNull(useCase, "useCase");
        Objects.requireNonNull(safetyMargin, "safetyMargin");
    }

    public static LambdaComponents create(LambdaConfig config) {
        Objects.requireNonNull(config, "config");
        ObjectMapper mapper = new ObjectMapper();
        SdkHttpClient http = AwsClients.httpClient(config);
        S3Client s3 = AwsClients.s3(config, http);
        DynamoDbClient dynamo = AwsClients.dynamoDb(config, http);

        IngestEventUseCase useCase = new IngestEventUseCase(
                new ClasspathAsyncApiValidator(),
                new DynamoProcessedEventStore(dynamo, config.dedupTable(), config.dedupTtlDays()),
                new Sha256UserRegisteredPseudonymizer(),
                new DefaultDomainEnricher(),
                new S3DataLakeWriter(s3, config.datalakeBucket()),
                mapper,
                Clock.systemUTC());
        return new LambdaComponents(useCase, config.safetyMargin());
    }
}
