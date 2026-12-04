package com.urbanmove.history.infrastructure.aws;

import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.sqs.SqsClient;

import com.urbanmove.history.infrastructure.ServiceConfig;

/** Clientes del AWS SDK con timeouts explícitos y reintentos. */
public final class AwsClients {
    private AwsClients() {
    }

    public static SdkHttpClient longPollingHttpClient(int waitSeconds) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public static SqsClient sqs(ServiceConfig config, SdkHttpClient http) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
