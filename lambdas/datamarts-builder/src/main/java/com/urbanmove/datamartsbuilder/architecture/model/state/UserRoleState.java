package com.urbanmove.datamartsbuilder.architecture.model.state;

import java.time.Instant;

import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserRole;

/** Rol persistido de un usuario para enriquecer dm_users cuando los eventos llegan fuera de orden. */
public record UserRoleState(
        UserId userId,
        UserRole role,
        Instant registeredAt) {

    public UserRoleState {
        if (userId == null) {
            throw new IllegalArgumentException("userId must not be null");
        }
        if (role == null) {
            throw new IllegalArgumentException("role must not be null");
        }
        if (registeredAt == null) {
            throw new IllegalArgumentException("registeredAt must not be null");
        }
    }
}
