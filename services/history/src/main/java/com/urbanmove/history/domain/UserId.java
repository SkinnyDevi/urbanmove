package com.urbanmove.history.domain;

/** Identificador de usuario con el formato de los contratos (common.schema.json: ^usr-[a-z0-9-]+$). */
public record UserId(String value) {
}
