package com.urbanmove.identity.unit;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.PageRequest;
import com.urbanmove.identity.architecture.model.account.UserFilter;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.DeletedAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.ports.in.administration.ListUsers;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.SeedUserWriter;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.UserDeletionWriter;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.UserRegistrationWriter;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.UserRolesWriter;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Almacén en memoria seguro para hilos que reproduce las invariantes atómicas y paginación de DynamoDB. */
final class InMemoryIdentityStore
        implements UserReader, UserRegistrationWriter, UserRolesWriter, UserDeletionWriter, SeedUserWriter,
                IdempotencyStore {

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);
    private static final Pattern CURSOR_SORT_KEY_PATTERN =
            Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z#usr-[a-z0-9-]+$");

    private final Map<UserId, UserAccount> usersById = new HashMap<>();
    private final Map<EmailAddress, UserId> emailLocks = new HashMap<>();
    private final Map<UUID, IdempotencyRecord> idempotencyRecords = new HashMap<>();
    private final List<EventDispatcher.OutgoingEvent> persistedOutbox = new ArrayList<>();
    private long activeAdminCount = 0L;

    @Override
    public synchronized Lookup<UserAccount> findById(UserId userId) {
        UserAccount account = usersById.get(userId);
        if (account == null) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(account);
    }

    @Override
    public synchronized Lookup<UserAccount> findByEmail(EmailAddress email) {
        UserId userId = emailLocks.get(email);
        if (userId == null) {
            return new Lookup.NotFound<>();
        }
        UserAccount account = usersById.get(userId);
        if (account == null) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(account);
    }

    @Override
    public synchronized ListOutcome list(UserFilter filter, PageRequest page) {
        String after = null;
        if (page.cursor().isPresent()) {
            Optional<String> decoded = tryDecodeCursor(page.cursor().get());
            if (decoded.isEmpty()) {
                return new ListOutcome.InvalidCursor();
            }
            after = decoded.get();
        }
        String exclusiveAfter = after;

        List<UserAccount> filtered = usersById.values().stream()
                .filter(account -> filter.role().map(r -> account.roles().contains(r)).orElse(true))
                .filter(account -> filter.state().map(state -> switch (state) {
                    case ACTIVE -> account instanceof ActiveAccount;
                    case DELETED -> account instanceof DeletedAccount;
                }).orElse(true))
                .sorted(Comparator.comparing(InMemoryIdentityStore::sortKey))
                .filter(account -> exclusiveAfter == null
                        || sortKey(account).compareTo(exclusiveAfter) > 0)
                .toList();

        boolean hasMore = filtered.size() > page.limit();
        List<UserAccount> pageItems = hasMore ? filtered.subList(0, page.limit()) : filtered;
        Optional<String> nextCursor = hasMore
                ? Optional.of(encodeCursor(sortKey(pageItems.getLast())))
                : Optional.empty();
        return new ListOutcome.Listed(new ListUsers.Page(pageItems, nextCursor));
    }

    @Override
    public synchronized Lookup<IdempotencyRecord> find(UUID idempotencyKey) {
        IdempotencyRecord record = idempotencyRecords.get(idempotencyKey);
        if (record == null) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(record);
    }

    @Override
    public synchronized CreateRegistrationOutcome createWithRegistration(
            ActiveAccount account,
            UUID idempotencyKey,
            IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events) {
        if (idempotencyRecords.containsKey(idempotencyKey)) {
            return new CreateRegistrationOutcome.IdempotencyKeyConflict();
        }
        if (emailLocks.containsKey(account.email())) {
            return new CreateRegistrationOutcome.EmailConflict();
        }
        usersById.put(account.userId(), account);
        emailLocks.put(account.email(), account.userId());
        idempotencyRecords.put(idempotencyKey, idempotencyRecord);
        persistedOutbox.addAll(events);
        if (account.roles().contains(Role.ADMIN)) {
            activeAdminCount++;
        }
        return new CreateRegistrationOutcome.Created();
    }

    @Override
    public synchronized CreateSeededOutcome createSeeded(
            ActiveAccount account,
            List<EventDispatcher.OutgoingEvent> events) {
        if (usersById.containsKey(account.userId()) || emailLocks.containsKey(account.email())) {
            return new CreateSeededOutcome.AlreadyExists();
        }
        usersById.put(account.userId(), account);
        emailLocks.put(account.email(), account.userId());
        persistedOutbox.addAll(events);
        if (account.roles().contains(Role.ADMIN)) {
            activeAdminCount++;
        }
        return new CreateSeededOutcome.Created();
    }

    @Override
    public synchronized UpdateRolesOutcome updateRoles(
            ActiveAccount updatedAccount, RoleSet previousRoles, long expectedVersion) {
        UserAccount existing = usersById.get(updatedAccount.userId());
        if (existing == null) {
            return new UpdateRolesOutcome.NotFound();
        }
        if (existing.version() != expectedVersion || !(existing instanceof ActiveAccount)) {
            return new UpdateRolesOutcome.ConcurrentUpdate();
        }
        boolean hadAdmin = previousRoles.contains(Role.ADMIN);
        boolean hasAdmin = updatedAccount.roles().contains(Role.ADMIN);
        if (hadAdmin && !hasAdmin) {
            if (activeAdminCount <= 1L) {
                return new UpdateRolesOutcome.LastAdminConflict();
            }
            activeAdminCount--;
        } else if (!hadAdmin && hasAdmin) {
            activeAdminCount++;
        }
        usersById.put(updatedAccount.userId(), updatedAccount);
        return new UpdateRolesOutcome.Updated();
    }

    @Override
    public synchronized DeleteAccountOutcome deleteAccount(
            DeletedAccount deletedAccount,
            EmailAddress releasedEmail,
            long expectedVersion) {
        UserAccount existing = usersById.get(deletedAccount.userId());
        if (existing == null) {
            return new DeleteAccountOutcome.NotFound();
        }
        if (existing.version() != expectedVersion || !(existing instanceof ActiveAccount)) {
            return new DeleteAccountOutcome.ConcurrentUpdate();
        }
        if (deletedAccount.roles().contains(Role.ADMIN)) {
            if (activeAdminCount <= 1L) {
                return new DeleteAccountOutcome.LastAdminConflict();
            }
            activeAdminCount--;
        }
        usersById.put(deletedAccount.userId(), deletedAccount);
        emailLocks.remove(releasedEmail, deletedAccount.userId());
        return new DeleteAccountOutcome.Deleted();
    }

    synchronized void putStaleEmailMapping(EmailAddress email, DeletedAccount deletedAccount) {
        usersById.put(deletedAccount.userId(), deletedAccount);
        emailLocks.put(email, deletedAccount.userId());
    }

    synchronized List<EventDispatcher.OutgoingEvent> persistedOutbox() {
        return List.copyOf(persistedOutbox);
    }

    synchronized boolean hasEmailLock(EmailAddress email) {
        return emailLocks.containsKey(email);
    }

    private static String sortKey(UserAccount account) {
        return TIMESTAMP.format(account.createdAt()) + "#" + account.userId().value();
    }

    private static String encodeCursor(String sortKey) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(sortKey.getBytes(StandardCharsets.UTF_8));
    }

    private static Optional<String> tryDecodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return Optional.empty();
        }
        try {
            String sortKey = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            if (CURSOR_SORT_KEY_PATTERN.matcher(sortKey).matches() && encodeCursor(sortKey).equals(cursor)) {
                return Optional.of(sortKey);
            }
        } catch (IllegalArgumentException ignored) {
            // Cursor mal formado.
        }
        return Optional.empty();
    }
}
