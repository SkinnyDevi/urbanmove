package com.urbanmove.reservations.architecture.model.access;

import com.urbanmove.reservations.architecture.model.ParseResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Conjunto no vacío e inmutable de roles oficiales asignados a una cuenta o invocador. */
public record RoleSet(Set<Role> values) {

    public RoleSet {
        switch (validateSet(values)) {
            case ParseResult.Valid<Set<Role>> valid -> values = valid.value();
            case ParseResult.Invalid<Set<Role>> invalid ->
                    throw new IllegalArgumentException("Invalid role set: " + invalid.reason());
        }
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

    public Role primaryRole() {
        if (values.contains(Role.ADMIN)) {
            return Role.ADMIN;
        }
        if (values.contains(Role.MAINTENANCE)) {
            return Role.MAINTENANCE;
        }
        return Role.USER;
    }

    public List<String> toValues() {
        return values.stream().map(Role::value).toList();
    }

    public static ParseRolesResult parse(List<String> rawRoles) {
        if (rawRoles == null) {
            return new ParseRolesResult.Invalid(
                    List.of(new ItemError(-1, "must be a non-empty list")));
        }
        if (rawRoles.isEmpty()) {
            return new ParseRolesResult.Invalid(
                    List.of(new ItemError(-1, "must contain at least one role")));
        }

        List<ItemError> errors = new ArrayList<>();
        Set<Role> parsedRoles = EnumSet.noneOf(Role.class);
        for (int index = 0; index < rawRoles.size(); index++) {
            switch (Role.parse(rawRoles.get(index))) {
                case ParseResult.Invalid<Role> invalid ->
                        errors.add(new ItemError(index, invalid.reason()));
                case ParseResult.Valid<Role> valid -> {
                    if (!parsedRoles.add(valid.value())) {
                        errors.add(new ItemError(index, "duplicate role: " + valid.value().value()));
                    }
                }
            }
        }
        if (!errors.isEmpty()) {
            return new ParseRolesResult.Invalid(errors);
        }
        return new ParseRolesResult.Valid(new RoleSet(parsedRoles));
    }

    private static ParseResult<Set<Role>> validateSet(Set<Role> raw) {
        if (raw == null || raw.isEmpty()) {
            return new ParseResult.Invalid<>("must contain at least one role");
        }
        EnumSet<Role> normalized = EnumSet.noneOf(Role.class);
        for (Role role : raw) {
            if (role == null) {
                return new ParseResult.Invalid<>("must not contain null roles");
            }
            normalized.add(role);
        }
        return new ParseResult.Valid<>(Collections.unmodifiableSet(normalized));
    }

    /** Error de validación de roles, con índice -1 para errores de colección. */
    public record ItemError(int index, String reason) {
    }

    /** Resultado sellado del análisis de una lista de roles. */
    public sealed interface ParseRolesResult permits ParseRolesResult.Valid, ParseRolesResult.Invalid {

        /** Conjunto de roles válido. */
        record Valid(RoleSet value) implements ParseRolesResult {
        }

        /** Lista no vacía de errores detectados al validar los roles. */
        record Invalid(List<ItemError> errors) implements ParseRolesResult {

            public Invalid {
                errors = List.copyOf(errors);
            }
        }
    }
}
