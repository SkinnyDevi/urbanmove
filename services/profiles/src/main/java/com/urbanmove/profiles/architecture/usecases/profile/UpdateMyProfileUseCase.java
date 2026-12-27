package com.urbanmove.profiles.architecture.usecases.profile;

import com.urbanmove.profiles.architecture.model.TransitionResult;
import com.urbanmove.profiles.architecture.model.access.Caller;
import com.urbanmove.profiles.architecture.model.access.Role;
import com.urbanmove.profiles.architecture.model.profile.PatchField;
import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.ProfilePatch;
import com.urbanmove.profiles.architecture.model.profile.ZoneId;
import com.urbanmove.profiles.architecture.ports.in.profile.UpdateMyProfile;
import com.urbanmove.profiles.architecture.ports.out.Lookup;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileReader;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileWriter;
import com.urbanmove.profiles.architecture.ports.out.zones.ZoneCatalog;

import java.time.Clock;
import java.util.Objects;

/** Caso de uso: actualizar parcialmente el perfil propio con bloqueo optimista y validación de zona. */
public final class UpdateMyProfileUseCase implements UpdateMyProfile {

    private final ProfileReader profileReader;
    private final ProfileWriter profileWriter;
    private final ZoneCatalog zoneCatalog;
    private final Clock clock;

    public UpdateMyProfileUseCase(
            ProfileReader profileReader,
            ProfileWriter profileWriter,
            ZoneCatalog zoneCatalog,
            Clock clock) {
        this.profileReader = Objects.requireNonNull(profileReader, "profileReader");
        this.profileWriter = Objects.requireNonNull(profileWriter, "profileWriter");
        this.zoneCatalog = Objects.requireNonNull(zoneCatalog, "zoneCatalog");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (!(command.caller() instanceof Caller.Human human) || !human.hasRole(Role.USER)) {
            return new Result.Forbidden();
        }
        return switch (profileReader.findById(human.userId())) {
            case Lookup.NotFound<Profile> ignored -> new Result.NotFound();
            case Lookup.Found<Profile>(Profile.Deleted deleted) -> handleDeleted(deleted, command.patch());
            case Lookup.Found<Profile>(Profile.Active active) -> handleActive(active, command);
        };
    }

    private Result handleDeleted(Profile.Deleted deleted, ProfilePatch patch) {
        return switch (deleted.applyPatch(patch, clock.instant())) {
            case TransitionResult.Rejected<Profile.Active, Profile.Action>(var action, var reason) ->
                    new Result.InvalidState(deleted, action, reason);
            case TransitionResult.Transitioned<Profile.Active, Profile.Action> ignored ->
                    throw new IllegalStateException("Deleted profile cannot transition to Active");
        };
    }

    private Result handleActive(Profile.Active active, Command command) {
        if (active.version() != command.expectedVersion()) {
            return new Result.ConcurrentUpdate();
        }
        if (command.patch().homeZoneId() instanceof PatchField.Set<ZoneId>(ZoneId zoneId)) {
            return switch (zoneCatalog.checkExists(zoneId)) {
                case EXISTS -> applyAndPersist(active, command);
                case NOT_FOUND -> new Result.UnknownZone(zoneId);
                case UNAVAILABLE -> new Result.ZonesUnavailable();
            };
        }
        return applyAndPersist(active, command);
    }

    private Result applyAndPersist(Profile.Active active, Command command) {
        return switch (active.applyPatch(command.patch(), clock.instant())) {
            case TransitionResult.Rejected<Profile.Active, Profile.Action>(var action, var reason) ->
                    new Result.InvalidState(active, action, reason);
            case TransitionResult.Transitioned<Profile.Active, Profile.Action>(Profile.Active updated) ->
                    persistUpdate(updated, command.expectedVersion());
        };
    }

    private Result persistUpdate(Profile.Active updated, long expectedVersion) {
        return switch (profileWriter.update(updated, expectedVersion)) {
            case ProfileWriter.UpdateOutcome.Updated ignored -> new Result.Updated(updated);
            case ProfileWriter.UpdateOutcome.ConcurrentUpdate ignored -> new Result.ConcurrentUpdate();
            case ProfileWriter.UpdateOutcome.NotFound ignored -> new Result.NotFound();
        };
    }
}
