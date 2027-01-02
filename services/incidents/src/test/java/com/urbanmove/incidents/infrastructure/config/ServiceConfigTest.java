package com.urbanmove.incidents.infrastructure.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.infrastructure.http.ServiceUrl;
import com.urbanmove.incidents.infrastructure.in.http.Tokens;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Configuración leída de las variables de entorno. */
class ServiceConfigTest {

    private static final Map<String, String> REQUIRED = Map.of(
            "AVAILABILITY_URL", "http://availability:8080",
            "MAINTENANCE_URL", "https://maintenance",
            "JWT_SECRET", Tokens.SECRET.value());

    @Test
    void onlyTheRequiredVariablesAreNeeded() {
        assertEquals(
                new ServiceConfig(
                        8080, "us-east-1", Optional.empty(), "urbanmove-incidents", false,
                        new ServiceUrl(URI.create("http://availability:8080")),
                        new ServiceUrl(URI.create("https://maintenance")),
                        Tokens.SECRET),
                ServiceConfig.fromEnvironment(REQUIRED));
    }

    @Test
    void everyVariableIsRead() {
        ServiceConfig config = ServiceConfig.fromEnvironment(with(Map.of(
                "PORT", "0",
                "AWS_REGION", "eu-west-1",
                "AWS_ENDPOINT_URL", "http://localstack:4566",
                "DYNAMODB_TABLE", "other",
                "DYNAMODB_CREATE_TABLE", "true")));
        assertEquals(0, config.port());
        assertEquals("eu-west-1", config.awsRegion());
        assertEquals(Optional.of(URI.create("http://localstack:4566")), config.awsEndpoint());
        assertEquals("other", config.table());
        assertTrue(config.createTable());
    }

    @ParameterizedTest
    @ValueSource(strings = {"AVAILABILITY_URL", "MAINTENANCE_URL", "JWT_SECRET"})
    void aMissingRequiredVariableIsNamed(String name) {
        Map<String, String> missing = new HashMap<>(REQUIRED);
        missing.remove(name);
        assertRejected("Environment variable " + name + " is required", missing);
        assertRejected("Environment variable " + name + " is required", with(Map.of(name, " ")));
    }

    @Test
    void aBlankOptionalVariableHasItsDefault() {
        assertEquals(ServiceConfig.fromEnvironment(REQUIRED), ServiceConfig.fromEnvironment(with(Map.of(
                "PORT", "", "AWS_REGION", " ", "AWS_ENDPOINT_URL", "", "DYNAMODB_TABLE", "",
                "DYNAMODB_CREATE_TABLE", ""))));
    }

    @ParameterizedTest
    @CsvSource({
        "PORT, private, must be an integer between 0 and 65535",
        "PORT, -1, must be an integer between 0 and 65535",
        "PORT, 65536, must be an integer between 0 and 65535",
        "PORT, 99999999999, must be an integer between 0 and 65535",
        "DYNAMODB_CREATE_TABLE, private, must be true or false",
        "DYNAMODB_CREATE_TABLE, TRUE, must be true or false",
        "AWS_ENDPOINT_URL, private, must be an absolute HTTP(S) URL",
        "AVAILABILITY_URL, '//private', must be an absolute HTTP(S) URL",
        "AVAILABILITY_URL, 'http://a private', must be an absolute HTTP(S) URL",
        "MAINTENANCE_URL, ftp://private, must be an absolute HTTP(S) URL",
        "MAINTENANCE_URL, http:private, must be an absolute HTTP(S) URL"
    })
    void anInvalidVariableIsNamedWithoutItsValue(String name, String value, String rule) {
        assertRejected("Environment variable " + name + " " + rule, with(Map.of(name, value)));
    }

    @Test
    void theSecretIsNeverShownAndIsNotChanged() {
        assertRejected(
                "JWT_SECRET must have at least 32 characters and 32 UTF-8 bytes",
                with(Map.of("JWT_SECRET", "private-and-short")));
        assertFalse(ServiceConfig.fromEnvironment(REQUIRED).toString().contains(Tokens.SECRET.value()));
        String spaced = Tokens.SECRET.value() + " ";
        assertEquals(
                spaced, ServiceConfig.fromEnvironment(with(Map.of("JWT_SECRET", spaced))).jwtSecret().value());
    }

    private static Map<String, String> with(Map<String, String> changes) {
        Map<String, String> environment = new HashMap<>(REQUIRED);
        environment.putAll(changes);
        return environment;
    }

    private static void assertRejected(String message, Map<String, String> environment) {
        var rejection = assertThrows(
                IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(environment));
        assertEquals(message, rejection.getMessage());
    }
}
