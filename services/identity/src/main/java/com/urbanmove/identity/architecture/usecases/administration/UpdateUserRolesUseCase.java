package com.urbanmove.identity.architecture.usecases.administration;

import com.urbanmove.identity.architecture.model.TransitionResult;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.ports.in.administration.UpdateUserRoles;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.architecture.ports.out.persistence.UserWriter;

import java.time.Clock;
import java.util.Objects;

/** Caso de uso: reemplazar los roles de una cuenta activa con bloqueo optimista. */
public final class UpdateUserRolesUseCase implements UpdateUserRoles {

    private final UserReader userReader;
    private final UserWriter userWriter;
    private final Clock clock;

    public UpdateUserRolesUseCase(UserReader userReader, UserWriter userWriter, Clock clock) {
        this.userReader = Objects.requireNonNull(userReader, "userReader");
        this.userWriter = Objects.requireNonNull(userWriter, "userWriter");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (!command.caller().isHumanAdmin()) {
            return new Result.Forbidden();
        }
        return switch (userReader.findById(command.userId())) {
            case Lookup.NotFound<UserAccount> missing -> new Result.NotFound();
            case Lookup.Found<UserAccount>(UserAccount account) ->
                    applyRoleUpdate(account, command.roles());
        };
    }

    private Result applyRoleUpdate(UserAccount account, RoleSet newRoles) {
        return switch (account.replaceRoles(newRoles, clock.instant())) {
            case TransitionResult.Rejected<UserAccount.Active, UserAccount.Action>(
                    UserAccount.Action action, String reason) ->
                    new Result.InvalidState(account, action, reason);
            case TransitionResult.Transitioned<UserAccount.Active, UserAccount.Action>(
                    UserAccount.Active updated) ->
                    switch (userWriter.updateRoles(updated, account.roles(), account.version())) {
                        case UserWriter.UpdateRolesOutcome.Updated ok -> new Result.Updated(updated);
                        case UserWriter.UpdateRolesOutcome.ConcurrentUpdate conflict ->
                                new Result.ConcurrentUpdate();
                        case UserWriter.UpdateRolesOutcome.NotFound missing -> new Result.NotFound();
                        case UserWriter.UpdateRolesOutcome.LastAdminConflict lastAdmin ->
                                new Result.LastAdminCannotBeRemoved();
                    };
        };
    }
}
