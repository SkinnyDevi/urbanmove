package com.urbanmove.incidents.architecture.model.access;

import java.util.EnumSet;
import java.util.Set;

/** Conjunto no vacío de roles de un invocador. */
public record RoleSet(Set<Role> values) {

    public RoleSet {
        values = Set.copyOf(values);
        if (values.isEmpty()) {
            throw new IllegalArgumentException("roles must not be empty");
        }
    }

    public static RoleSet of(Role first, Role... rest) {
        return new RoleSet(EnumSet.of(first, rest));
    }

    public boolean contains(Role role) {
        return values.contains(role);
    }
}
