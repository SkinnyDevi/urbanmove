package com.urbanmove.profiles.unit;

import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.ports.out.Lookup;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProcessedEvents;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileReader;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileWriter;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Doble en memoria thread-safe con semántica LSP exacta de persistencia e idempotencia. */
final class InMemoryProfilesStore implements ProfileReader, ProfileWriter, ProcessedEvents {

    private final Map<UserId, Profile> profiles = new HashMap<>();
    private final Map<UUID, Instant> processedEvents = new HashMap<>();

    @Override
    public synchronized Lookup<Profile> findById(UserId userId) {
        Profile profile = profiles.get(userId);
        if (profile == null) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(profile);
    }

    @Override
    public synchronized UpdateOutcome update(Profile.Active updated, long expectedVersion) {
        Profile existing = profiles.get(updated.userId());
        if (existing == null) {
            return new UpdateOutcome.NotFound();
        }
        if (!(existing instanceof Profile.Active active) || active.version() != expectedVersion) {
            return new UpdateOutcome.ConcurrentUpdate();
        }
        profiles.put(updated.userId(), updated);
        return new UpdateOutcome.Updated();
    }

    @Override
    public synchronized DeleteActiveOutcome deleteActive(
            Profile.Deleted deleted, long expectedVersion) {
        Profile existing = profiles.get(deleted.userId());
        if (!(existing instanceof Profile.Active active) || active.version() != expectedVersion) {
            return new DeleteActiveOutcome.ConcurrentUpdate();
        }
        profiles.put(deleted.userId(), deleted);
        return new DeleteActiveOutcome.Deleted();
    }

    @Override
    public synchronized CreateTombstoneOutcome createTombstone(Profile.Deleted tombstone) {
        if (profiles.containsKey(tombstone.userId())) {
            return new CreateTombstoneOutcome.AlreadyExists();
        }
        profiles.put(tombstone.userId(), tombstone);
        return new CreateTombstoneOutcome.Created();
    }

    @Override
    public synchronized CreateFromEventOutcome createFromEvent(
            Profile.Active profile, UUID eventId, Instant processedAt) {
        if (processedEvents.containsKey(eventId)) {
            return new CreateFromEventOutcome.DuplicateEvent();
        }
        if (profiles.containsKey(profile.userId())) {
            return new CreateFromEventOutcome.ProfileAlreadyExists();
        }
        profiles.put(profile.userId(), profile);
        processedEvents.put(eventId, processedAt);
        return new CreateFromEventOutcome.Created();
    }

    @Override
    public synchronized boolean exists(UUID eventId) {
        return processedEvents.containsKey(eventId);
    }

    @Override
    public synchronized MarkOutcome markProcessed(UUID eventId, Instant processedAt) {
        if (processedEvents.containsKey(eventId)) {
            return MarkOutcome.DUPLICATE;
        }
        processedEvents.put(eventId, processedAt);
        return MarkOutcome.MARKED;
    }

    synchronized void seed(Profile profile) {
        profiles.put(profile.userId(), profile);
    }

    synchronized int processedCount() {
        return processedEvents.size();
    }
}
