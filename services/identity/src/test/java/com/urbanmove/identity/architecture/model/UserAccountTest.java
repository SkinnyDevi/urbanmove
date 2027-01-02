package com.urbanmove.identity.architecture.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.AccountChange;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.DeletedAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.DomainEvent;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import java.time.Instant;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Pruebas unitarias del agregado UserAccount y su máquina de estados sellada. */
@DisplayName("UserAccount · máquina de estados e invariantes")
final class UserAccountTest {

    private static final UserId USER_ID = new UserId("usr-0001");
    private static final EmailAddress EMAIL = new EmailAddress("laura@example.com");
    private static final PasswordHash PASSWORD_HASH = new PasswordHash("pbkdf2:210000:salt:hash");
    private static final FullName FULL_NAME = new FullName("Laura Santana");
    private static final Instant T0 = Instant.parse("2026-11-15T08:55:00Z");
    private static final Instant T1 = Instant.parse("2026-11-15T10:15:00Z");

    @Nested
    @DisplayName("Matriz estado × acción")
    final class StateMatrix {

        @ParameterizedTest(name = "{0} --{1}--> {2}")
        @MethodSource("transitions")
        @DisplayName("Evalúa todas las combinaciones de estado y acción")
        void evaluatesAllStateAndActionCombinations(
                String fromState,
                UserAccount.Action action,
                String expectedOutcome,
                UserAccount initialAccount) {
            RoleSet updatedRoles = RoleSet.of(Role.USER, Role.MAINTENANCE);

            switch (action) {
                case UPDATE_ROLES -> {
                    TransitionResult<ActiveAccount, UserAccount.Action> result =
                            initialAccount.replaceRoles(updatedRoles, T1);
                    if ("ACTIVE".equals(expectedOutcome)) {
                        var transitioned = assertInstanceOf(TransitionResult.Transitioned.class, result);
                        ActiveAccount updated = assertInstanceOf(ActiveAccount.class, transitioned.value());
                        assertEquals(USER_ID, updated.userId());
                        assertEquals(EMAIL, updated.email());
                        assertEquals(PASSWORD_HASH, updated.passwordHash());
                        assertEquals(updatedRoles, updated.roles());
                        assertEquals(initialAccount.version() + 1L, updated.version());
                        assertEquals(T0, updated.createdAt());
                        assertEquals(T1, updated.updatedAt());
                    } else {
                        var rejected = assertInstanceOf(TransitionResult.Rejected.class, result);
                        assertEquals(UserAccount.Action.UPDATE_ROLES, rejected.action());
                        assertEquals("Cannot update roles of a DELETED account.", rejected.reason());
                    }
                }
                case DELETE_ACCOUNT -> {
                    TransitionResult<DeletedAccount, UserAccount.Action> result =
                            initialAccount.delete(T1);
                    if ("DELETED".equals(expectedOutcome)) {
                        var transitioned = assertInstanceOf(TransitionResult.Transitioned.class, result);
                        DeletedAccount deleted = assertInstanceOf(DeletedAccount.class, transitioned.value());
                        assertEquals(USER_ID, deleted.userId());
                        assertEquals(initialAccount.roles(), deleted.roles());
                        assertEquals(initialAccount.version() + 1L, deleted.version());
                        assertEquals(T0, deleted.createdAt());
                        assertEquals(T1, deleted.updatedAt());
                        assertEquals(T1, deleted.deletedAt());
                    } else {
                        var rejected = assertInstanceOf(TransitionResult.Rejected.class, result);
                        assertEquals(UserAccount.Action.DELETE_ACCOUNT, rejected.action());
                        assertEquals("Account is already DELETED.", rejected.reason());
                    }
                }
            }
        }

        private static Stream<Arguments> transitions() {
            ActiveAccount active = new ActiveAccount(
                    USER_ID, EMAIL, PASSWORD_HASH, RoleSet.of(Role.USER), 1L, T0, T0);
            DeletedAccount deleted = new DeletedAccount(
                    USER_ID, RoleSet.of(Role.USER), 2L, T0, T0.plusSeconds(60), T0.plusSeconds(60));
            return Stream.of(
                    Arguments.of("ACTIVE", UserAccount.Action.UPDATE_ROLES, "ACTIVE", active),
                    Arguments.of("ACTIVE", UserAccount.Action.DELETE_ACCOUNT, "DELETED", active),
                    Arguments.of("DELETED", UserAccount.Action.UPDATE_ROLES, "REJECTED", deleted),
                    Arguments.of("DELETED", UserAccount.Action.DELETE_ACCOUNT, "REJECTED", deleted));
        }
    }

    @Nested
    @DisplayName("Fábrica e invariantes")
    final class FactoryAndInvariants {

        @Test
        @DisplayName("register crea una cuenta activa en versión 1 y registra UserRegistered")
        void registerCreatesActiveAccountAndRecordsUserRegisteredEvent() {
            RoleSet roles = RoleSet.of(Role.USER, Role.ADMIN);

            AccountChange registered = ActiveAccount.register(
                    USER_ID, EMAIL, PASSWORD_HASH, FULL_NAME, roles, T0);

            ActiveAccount account = registered.account();
            assertEquals(USER_ID, account.userId());
            assertEquals(EMAIL, account.email());
            assertEquals(PASSWORD_HASH, account.passwordHash());
            assertEquals(roles, account.roles());
            assertEquals(1L, account.version());
            assertEquals(T0, account.createdAt());
            assertEquals(T0, account.updatedAt());

            assertEquals(1, registered.events().size());
            DomainEvent.UserRegistered event = assertInstanceOf(
                    DomainEvent.UserRegistered.class, registered.events().getFirst());
            assertEquals(USER_ID, event.userId());
            assertEquals(EMAIL, event.email());
            assertEquals(FULL_NAME, event.fullName());
            assertEquals(Role.ADMIN, event.role());
            assertEquals(T0, event.occurredAt());
        }

        @Test
        @DisplayName("Active rechaza versión menor que 1 o updatedAt anterior a createdAt")
        void activeEnforcesVersionAndTimestampInvariants() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new ActiveAccount(
                            USER_ID, EMAIL, PASSWORD_HASH, RoleSet.of(Role.USER), 0L, T0, T0));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new ActiveAccount(
                            USER_ID, EMAIL, PASSWORD_HASH, RoleSet.of(Role.USER), 1L, T1, T0));
        }

        @Test
        @DisplayName("Deleted rechaza versión menor que 1 o marcas temporales anteriores a createdAt")
        void deletedEnforcesVersionAndTimestampInvariants() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new DeletedAccount(
                            USER_ID, RoleSet.of(Role.USER), 0L, T0, T0, T0));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new DeletedAccount(
                            USER_ID, RoleSet.of(Role.USER), 1L, T1, T0, T1));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new DeletedAccount(
                            USER_ID, RoleSet.of(Role.USER), 1L, T1, T1, T0));
        }

        @Test
        @DisplayName("Las transiciones de Active rechazan un instante anterior a createdAt")
        void activeTransitionsRejectTimestampBeforeCreatedAt() {
            ActiveAccount active = new ActiveAccount(
                    USER_ID, EMAIL, PASSWORD_HASH, RoleSet.of(Role.USER), 1L, T1, T1);

            assertThrows(
                    IllegalArgumentException.class,
                    () -> active.replaceRoles(RoleSet.of(Role.ADMIN), T0));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> active.delete(T0));
        }
    }
}
