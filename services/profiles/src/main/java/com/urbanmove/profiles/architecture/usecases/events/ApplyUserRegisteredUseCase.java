package com.urbanmove.profiles.architecture.usecases.events;

import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.ports.in.events.ApplyUserRegistered;
import com.urbanmove.profiles.architecture.ports.out.Lookup;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProcessedEvents;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileReader;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileWriter;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Caso de uso: proyectar UserRegistered de forma idempotente sin sobrescribir ni resucitar datos. */
public final class ApplyUserRegisteredUseCase implements ApplyUserRegistered {

    private final ProfileReader profileReader;
    private final ProfileWriter profileWriter;
    private final ProcessedEvents processedEvents;
    private final Clock clock;

    public ApplyUserRegisteredUseCase(
            ProfileReader profileReader,
            ProfileWriter profileWriter,
            ProcessedEvents processedEvents,
            Clock clock) {
        this.profileReader = Objects.requireNonNull(profileReader, "profileReader");
        this.profileWriter = Objects.requireNonNull(profileWriter, "profileWriter");
        this.processedEvents = Objects.requireNonNull(processedEvents, "processedEvents");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (processedEvents.exists(command.eventId())) {
            return new Result.Duplicate();
        }
        Instant now = clock.instant();
        return switch (profileReader.findById(command.userId())) {
            case Lookup.Found<Profile>(Profile.Deleted ignored) ->
                    markExisting(command.eventId(), now, new Result.IgnoredDeleted());
            case Lookup.Found<Profile>(Profile.Active ignored) ->
                    markExisting(command.eventId(), now, new Result.AlreadyExists());
            case Lookup.NotFound<Profile> ignored -> createFromEvent(command, now);
        };
    }

    private Result createFromEvent(Command command, Instant now) {
        Profile.Active profile = Profile.fromRegistration(
                command.userId(), command.email(), command.fullName(), now);
        return switch (profileWriter.createFromEvent(profile, command.eventId(), now)) {
            case ProfileWriter.CreateFromEventOutcome.Created ignored -> new Result.Applied(profile);
            case ProfileWriter.CreateFromEventOutcome.DuplicateEvent ignored -> new Result.Duplicate();
            case ProfileWriter.CreateFromEventOutcome.ProfileAlreadyExists ignored ->
                    resolveExistingAfterConflict(command, now);
        };
    }

    private Result resolveExistingAfterConflict(Command command, Instant now) {
        return switch (profileReader.findById(command.userId())) {
            case Lookup.Found<Profile>(Profile.Deleted ignored) ->
                    markExisting(command.eventId(), now, new Result.IgnoredDeleted());
            case Lookup.Found<Profile>(Profile.Active ignored) ->
                    markExisting(command.eventId(), now, new Result.AlreadyExists());
            case Lookup.NotFound<Profile> ignored ->
                    throw new IllegalStateException(
                            "Profile disappeared after ProfileAlreadyExists for "
                                    + command.userId().value());
        };
    }

    private Result markExisting(UUID eventId, Instant now, Result onMarked) {
        return switch (processedEvents.markProcessed(eventId, now)) {
            case MARKED -> onMarked;
            case DUPLICATE -> new Result.Duplicate();
        };
    }
}
