package com.urbanmove.rides.infrastructure.http.client;

import com.urbanmove.rides.infrastructure.http.context.RequestContext;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.function.Supplier;

/** Ajustes comunes de las llamadas HTTP a otros servicios. */
public record HttpClientSettings(
        HttpClient http, Duration timeout, Duration baseDelay, Supplier<RequestContext> requestContext) {}
