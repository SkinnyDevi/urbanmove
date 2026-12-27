package com.urbanmove.profiles.architecture.usecases.profile;

import com.urbanmove.profiles.architecture.model.TransitionResult;
import com.urbanmove.profiles.architecture.model.access.Caller;
import com.urbanmove.profiles.architecture.model.access.Role;
import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.ports.in.profile.DeleteMyProfile;
import com.urbanmove.profiles.architecture.ports.out.Lookup;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileReader;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileWriter;

import java.time.Clock;
import java.util.Objects;

/** Caso de uso: dar de baja lógica el perfil propio con lápida preventiva y reintento acotado. */
public final class DeleteMyProfileUseCase implements DeleteMyProfile {

    private static final int MAX_ATTEMPTS = 5;

    private final ProfileReader profileReader;
    private final ProfileWriter profileWriter;
    private final Clock clock;

    public DeleteMyProfileUseCase(
            ProfileReader profileReader, ProfileWriter profileWriter, Clock clock) {
        this.profileReader = Objects.requireNonNull(profileReader, "profileReader");
        this.profileWriter = Objects.requireNonNull(profileWriter, "profileWriter");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (!(command.caller() instanceof Caller.Human human) || !human.hasRole(Role.USER)) {
            return new Result.Forbidden();
        }
        UserId userId = human.userId();
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            AttemptOutcome outcome = tryDeleteOnce(userId);
            if (outcome instanceof AttemptOutcome.Done done) {
                return done.result();
            }
        }
        throw new IllegalStateException(
                "Could not delete profile after " + MAX_ATTEMPTS + " concurrent update attempts");
    }

    private AttemptOutcome tryDeleteOnce(UserId userId) {
        return switch (profileReader.findById(userId)) {
            case Lookup.Found<Profile>(Profile.Deleted ignored) ->
                    new AttemptOutcome.Done(new Result.AlreadyDeleted());
            case Lookup.Found<Profile>(Profile.Active active) -> deleteActive(active);
            case Lookup.NotFound<Profile> ignored -> createTombstone(userId);
        };
    }

    private AttemptOutcome deleteActive(Profile.Active active) {
        return switch (active.delete(clock.instant())) {
            case TransitionResult.Transitioned<Profile.Deleted, Profile.Action>(
                    Profile.Deleted deleted) -> persistActiveDeletion(deleted, active.version());
            case TransitionResult.Rejected<Profile.Deleted, Profile.Action> ignored ->
                    new AttemptOutcome.Done(new Result.AlreadyDeleted());
        };
    }

    private AttemptOutcome persistActiveDeletion(Profile.Deleted deleted, long expectedVersion) {
        return switch (profileWriter.deleteActive(deleted, expectedVersion)) {
            case ProfileWriter.DeleteActiveOutcome.Deleted ignored ->
                    new AttemptOutcome.Done(new Result.Deleted());
            case ProfileWriter.DeleteActiveOutcome.ConcurrentUpdate ignored ->
                    new AttemptOutcome.Retry();
        };
    }

    private AttemptOutcome createTombstone(UserId userId) {
        Profile.Deleted tombstone = Profile.tombstone(userId, clock.instant());
        return switch (profileWriter.createTombstone(tombstone)) {
            case ProfileWriter.CreateTombstoneOutcome.Created ignored ->
                    new AttemptOutcome.Done(new Result.TombstoneCreated());
            case ProfileWriter.CreateTombstoneOutcome.AlreadyExists ignored ->
                    new AttemptOutcome.Retry();
        };
    }

    /** Resultado interno de un intento de baja lógica. */
    private sealed interface AttemptOutcome permits AttemptOutcome.Done, AttemptOutcome.Retry {

        /** El intento produjo un resultado definitivo del caso de uso. */
        record Done(Result result) implements AttemptOutcome {
        }

        /** El intento chocó con una escritura paralela y debe reintentarse. */
        record Retry() implements AttemptOutcome {
        }
    }
}
