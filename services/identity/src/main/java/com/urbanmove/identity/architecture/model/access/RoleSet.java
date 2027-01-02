package com.urbanmove.identity.architecture.model.access;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Conjunto no vacío e inmutable de roles oficiales asignados a una cuenta o invocador. */
public record RoleSet(Set<Role> values) {

    public RoleSet {
        values = normalized(values);
    }

    public static RoleSet of(Role first, Role... rest) {
        Set<Role> roles = new LinkedHashSet<>();
        roles.add(first);
        Collections.addAll(roles, rest);
        return new RoleSet(roles);
    }

    public boolean contains(Role role) {
        return values.contains(role);
    }

    /** El de mayor privilegio. */
    public Role primaryRole() {
        if (values.contains(Role.ADMIN)) {
            return Role.ADMIN;
        }
        return values.contains(Role.MAINTENANCE) ? Role.MAINTENANCE : Role.USER;
    }

    public List<String> toValues() {
        return values.stream().map(Role::value).toList();
    }

    private static Set<Role> normalized(Set<Role> raw) {
        if (raw == null || raw.isEmpty()) {
            throw new IllegalArgumentException("Invalid role set: must contain at least one role");
        }
        if (raw.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("Invalid role set: must not contain null roles");
        }
        return Collections.unmodifiableSet(EnumSet.copyOf(raw));
    }
}
