package com.urbanmove.identity.architecture.usecases.account;

import com.urbanmove.identity.architecture.model.TransitionResult;
import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.ports.in.account.DeleteCurrentUser;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.architecture.ports.out.persistence.UserWriter;

import java.time.Clock;
import java.util.Objects;

/** Caso de uso: dar de baja lógica idempotente la cuenta del usuario autenticado. */
public final class DeleteCurrentUserUseCase implements DeleteCurrentUser {

    private static final int MAX_ATTEMPTS = 5;

    private final UserReader userReader;
    private final UserWriter userWriter;
    private final Clock clock;

    public DeleteCurrentUserUseCase(UserReader userReader, UserWriter userWriter, Clock clock) {
        this.userReader = Objects.requireNonNull(userReader, "userReader");
        this.userWriter = Objects.requireNonNull(userWriter, "userWriter");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (!(command.caller() instanceof Caller.Human human) || !human.hasRole(Role.USER)) {
            return new Result.Forbidden();
        }

        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            if (attemptDelete(human.userId()) instanceof AttemptOutcome.Done(Result result)) {
                return result;
            }
        }
        throw new IllegalStateException(
                "Could not delete user account after " + MAX_ATTEMPTS + " concurrent update attempts");
    }

    private AttemptOutcome attemptDelete(UserId userId) {
        return switch (userReader.findById(userId)) {
            case Lookup.NotFound<UserAccount> missing -> new AttemptOutcome.Done(new Result.NotFound());
            case Lookup.Found<UserAccount>(UserAccount.Deleted deleted) ->
                    new AttemptOutcome.Done(new Result.AlreadyDeleted());
            case Lookup.Found<UserAccount>(UserAccount.Active active) -> persistDeletion(active);
        };
    }

    private AttemptOutcome persistDeletion(UserAccount.Active active) {
        return switch (active.delete(clock.instant())) {
            case TransitionResult.Rejected<UserAccount.Deleted, UserAccount.Action> rejected ->
                    new AttemptOutcome.Done(new Result.AlreadyDeleted());
            case TransitionResult.Transitioned<UserAccount.Deleted, UserAccount.Action>(
                    UserAccount.Deleted deleted) ->
                    switch (userWriter.deleteAccount(deleted, active.email(), active.version())) {
                        case UserWriter.DeleteAccountOutcome.Deleted ok ->
                                new AttemptOutcome.Done(new Result.Deleted());
                        case UserWriter.DeleteAccountOutcome.NotFound missing ->
                                new AttemptOutcome.Done(new Result.NotFound());
                        case UserWriter.DeleteAccountOutcome.LastAdminConflict lastAdmin ->
                                new AttemptOutcome.Done(new Result.LastAdminCannotBeDeleted());
                        case UserWriter.DeleteAccountOutcome.ConcurrentUpdate conflict ->
                                new AttemptOutcome.Retry();
                    };
        };
    }

    /** Resultado interno de un intento de baja lógica frente a escrituras concurrentes. */
    private sealed interface AttemptOutcome permits AttemptOutcome.Done, AttemptOutcome.Retry {

        /** Intento concluido con el resultado definitivo del caso de uso. */
        record Done(Result result) implements AttemptOutcome {
        }

        /** Conflicto optimista que amerita releer la cuenta y reintentar. */
        record Retry() implements AttemptOutcome {
        }
    }
}
