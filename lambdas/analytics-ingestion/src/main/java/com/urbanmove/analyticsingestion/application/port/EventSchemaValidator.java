package com.urbanmove.analyticsingestion.application.port;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/** Puerto de validación de eventos frente a los contratos AsyncAPI (DIP). */
public interface EventSchemaValidator {
    List<String> validate(JsonNode event);
}
