package com.urbanmove.identity.architecture.model.access;

import com.urbanmove.identity.architecture.model.ParseResult;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** Analiza una lista de roles sin detenerse en el primer error. */
public final class RoleListParser {

    private RoleListParser() {
    }

    public static ParseRolesResult parse(List<String> rawRoles) {
        if (rawRoles == null) {
            return new ParseRolesResult.InvalidList("must be a non-empty list");
        }
        return rawRoles.isEmpty()
                ? new ParseRolesResult.InvalidList("must contain at least one role")
                : parseItems(rawRoles);
    }

    private static ParseRolesResult parseItems(List<String> rawRoles) {
        List<ParseRolesResult.ItemError> errors = new ArrayList<>();
        Set<Role> roles = EnumSet.noneOf(Role.class);
        for (int index = 0; index < rawRoles.size(); index++) {
            switch (Role.parse(rawRoles.get(index))) {
                case ParseResult.Invalid<Role>(var reason) ->
                        errors.add(new ParseRolesResult.ItemError(index, reason));
                case ParseResult.Valid<Role>(var role) -> {
                    if (!roles.add(role)) {
                        errors.add(new ParseRolesResult.ItemError(index, "duplicate role: " + role.value()));
                    }
                }
            }
        }
        return errors.isEmpty()
                ? new ParseRolesResult.Valid(new RoleSet(roles))
                : new ParseRolesResult.InvalidItems(List.copyOf(errors));
    }
}
