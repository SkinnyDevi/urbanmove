package com.urbanmove.identity.architecture.model.access;

import java.util.List;

/** Resultado de analizar una lista de roles; si falla, trae todos los errores y no solo el primero. */
public sealed interface ParseRolesResult {

    record Valid(RoleSet value) implements ParseRolesResult {}

    /** La lista no existe o está vacía. */
    record InvalidList(String reason) implements ParseRolesResult {}

    record InvalidItems(List<ItemError> errors) implements ParseRolesResult {}

    record ItemError(int index, String reason) {}
}
