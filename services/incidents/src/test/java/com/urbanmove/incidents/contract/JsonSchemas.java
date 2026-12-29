package com.urbanmove.incidents.contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.media.Schema;
import java.util.List;

/** Validación estricta de JSON, formatos incluidos, contra los esquemas de un contrato OpenAPI. */
interface JsonSchemas {

    SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12,
            builder -> builder.schemaRegistryConfig(
                    SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));

    static void assertValid(String name, Schema<?> schema, JsonNode value) {
        List<com.networknt.schema.Error> errors =
                REGISTRY.getSchema(Json31.mapper().<JsonNode>valueToTree(schema)).validate(value);
        if (!errors.isEmpty()) {
            throw new AssertionError(name + " breaks the contract: " + errors + "\n" + value);
        }
    }
}
