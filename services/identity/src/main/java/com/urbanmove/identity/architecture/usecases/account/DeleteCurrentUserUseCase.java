package com.urbanmove.identity.architecture.usecases.account;

import com.urbanmove.identity.architecture.model.TransitionResult;
import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.DeletedAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import com.urbanmove.identity.architecture.ports.in.account.DeleteCurrentUser;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.UserDeletionWriter;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;

/** Caso de uso: dar de baja lógica idempotente la cuenta del usuario autenticado. */
public final class DeleteCurrentUserUseCase implements DeleteCurrentUser {

    private static final int MAX_ATTEMPTS = 5;

    private final UserReader userReader;
    private final UserDeletionWriter deletionWriter;
    private final Clock clock;

    public DeleteCurrentUserUseCase(UserReader userReader, UserDeletionWriter deletionWriter, Clock clock) {
        this.userReader = Objects.requireNonNull(userReader, "userReader");
        this.deletionWriter = Objects.requireNonNull(deletionWriter, "deletionWriter");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (!(command.caller() instanceof Caller.Human human) || !human.hasRole(Role.USER)) {
            return new Result.Forbidden();
        }
        return deleteWithRetries(human.userId());
    }

    private Result deleteWithRetries(UserId userId) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Optional<Result> result = attemptDelete(userId);
            if (result.isPresent()) {
                return result.orElseThrow();
            }
        }
        throw new IllegalStateException(
                "Could not delete user account after " + MAX_ATTEMPTS + " concurrent update attempts");
    }

    /** Vacío si otra escritura se adelantó y hay que releer la cuenta. */
    private Optional<Result> attemptDelete(UserId userId) {
        return switch (userReader.findById(userId)) {
            case Lookup.NotFound<UserAccount> _ -> Optional.of(new Result.NotFound());
            case Lookup.Found<UserAccount>(DeletedAccount _) -> Optional.of(new Result.AlreadyDeleted());
            case Lookup.Found<UserAccount>(ActiveAccount active) -> delete(active);
        };
    }

    private Optional<Result> delete(ActiveAccount active) {
        return switch (active.delete(clock.instant())) {
            case TransitionResult.Rejected<DeletedAccount, UserAccount.Action> _ ->
                    Optional.of(new Result.AlreadyDeleted());
            case TransitionResult.Transitioned<DeletedAccount, UserAccount.Action>(var deleted) ->
                    persist(deleted, active);
        };
    }

    private Optional<Result> persist(DeletedAccount deleted, ActiveAccount previous) {
        return switch (deletionWriter.deleteAccount(deleted, previous.email(), previous.version())) {
            case UserDeletionWriter.DeleteAccountOutcome.Deleted _ -> Optional.of(new Result.Deleted());
            case UserDeletionWriter.DeleteAccountOutcome.NotFound _ -> Optional.of(new Result.NotFound());
            case UserDeletionWriter.DeleteAccountOutcome.LastAdminConflict _ ->
                    Optional.of(new Result.LastAdminCannotBeDeleted());
            case UserDeletionWriter.DeleteAccountOutcome.ConcurrentUpdate _ -> Optional.empty();
        };
    }
}
