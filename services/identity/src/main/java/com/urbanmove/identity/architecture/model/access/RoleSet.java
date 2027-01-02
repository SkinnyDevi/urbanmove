package com.urbanmove.identity.architecture.model.access;

import com.urbanmove.identity.architecture.model.ParseResult;
import java.util.ArrayList;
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

    public static ParseRolesResult parse(List<String> rawRoles) {
        if (rawRoles == null || rawRoles.isEmpty()) {
            return rejectedList(rawRoles == null ? "must be a non-empty list" : "must contain at least one role");
        }
        List<ParseRolesResult.ItemError> errors = new ArrayList<>();
        Set<Role> roles = EnumSet.noneOf(Role.class);
        for (int index = 0; index < rawRoles.size(); index++) {
            if (addTo(roles, rawRoles.get(index)) instanceof ParseResult.Invalid<Role>(String reason)) {
                errors.add(new ParseRolesResult.ItemError(index, reason));
            }
        }
        return errors.isEmpty()
                ? new ParseRolesResult.Valid(new RoleSet(roles))
                : new ParseRolesResult.Invalid(List.copyOf(errors));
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

    private static ParseRolesResult rejectedList(String reason) {
        return new ParseRolesResult.Invalid(List.of(new ParseRolesResult.ItemError(-1, reason)));
    }

    private static ParseResult<Role> addTo(Set<Role> roles, String raw) {
        ParseResult<Role> parsed = Role.parse(raw);
        if (parsed instanceof ParseResult.Valid<Role>(Role role) && !roles.add(role)) {
            return new ParseResult.Invalid<>("duplicate role: " + role.value());
        }
        return parsed;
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
