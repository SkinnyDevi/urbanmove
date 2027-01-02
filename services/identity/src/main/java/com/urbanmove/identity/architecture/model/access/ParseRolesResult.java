package com.urbanmove.identity.architecture.model.access;

import java.util.List;

/** Resultado de analizar una lista de roles; si falla, trae todos los errores y no solo el primero. */
public sealed interface ParseRolesResult {

    record Valid(RoleSet value) implements ParseRolesResult {}

    record Invalid(List<ItemError> errors) implements ParseRolesResult {}

    /** Error de un elemento de la lista, o de la lista entera si el índice es -1. */
    record ItemError(int index, String reason) {}
}
