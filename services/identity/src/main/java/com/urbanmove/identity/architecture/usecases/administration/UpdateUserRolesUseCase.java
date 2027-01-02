package com.urbanmove.identity.architecture.usecases.administration;

import com.urbanmove.identity.architecture.model.TransitionResult;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import com.urbanmove.identity.architecture.ports.in.administration.UpdateUserRoles;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.UserRolesWriter;
import java.time.Clock;
import java.util.Objects;

/** Caso de uso: reemplazar los roles de una cuenta activa con bloqueo optimista. */
public final class UpdateUserRolesUseCase implements UpdateUserRoles {

    private final UserReader userReader;
    private final UserRolesWriter rolesWriter;
    private final Clock clock;

    public UpdateUserRolesUseCase(UserReader userReader, UserRolesWriter rolesWriter, Clock clock) {
        this.userReader = Objects.requireNonNull(userReader, "userReader");
        this.rolesWriter = Objects.requireNonNull(rolesWriter, "rolesWriter");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (!command.caller().isHumanAdmin()) {
            return new Result.Forbidden();
        }
        return switch (userReader.findById(command.userId())) {
            case Lookup.NotFound<UserAccount> _ -> new Result.NotFound();
            case Lookup.Found<UserAccount>(var account) -> replaceRoles(account, command.roles());
        };
    }

    private Result replaceRoles(UserAccount account, RoleSet newRoles) {
        return switch (account.replaceRoles(newRoles, clock.instant())) {
            case TransitionResult.Rejected<ActiveAccount, UserAccount.Action>(var action, var reason) ->
                    new Result.InvalidState(account, action, reason);
            case TransitionResult.Transitioned<ActiveAccount, UserAccount.Action>(var updated) ->
                    persist(updated, account);
        };
    }

    private Result persist(ActiveAccount updated, UserAccount previous) {
        return switch (rolesWriter.updateRoles(updated, previous.roles(), previous.version())) {
            case UserRolesWriter.UpdateRolesOutcome.Updated _ -> new Result.Updated(updated);
            case UserRolesWriter.UpdateRolesOutcome.ConcurrentUpdate _ -> new Result.ConcurrentUpdate();
            case UserRolesWriter.UpdateRolesOutcome.NotFound _ -> new Result.NotFound();
            case UserRolesWriter.UpdateRolesOutcome.LastAdminConflict _ -> new Result.LastAdminCannotBeRemoved();
        };
    }
}
