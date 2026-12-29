package com.urbanmove.incidents.infrastructure.in.http;

/** Dato de la petición que no cumple el contrato, sin repetir lo que se envió. */
record FieldError(String field, String message) {
}
