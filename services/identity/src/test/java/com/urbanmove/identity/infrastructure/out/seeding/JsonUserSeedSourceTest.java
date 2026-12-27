package com.urbanmove.identity.infrastructure.out.seeding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.ports.out.seeding.UserSeedSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class JsonUserSeedSourceTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void loadsDemoUsersFromClasspathWithoutPasswords() {
        JsonUserSeedSource source = new JsonUserSeedSource("classpath:seed/users.json", json);

        List<UserSeedSource.SeedUser> users = source.load();

        assertEquals(3, users.size());
        assertEquals("usr-demo-user", users.get(0).userId().value());
        assertEquals("user@urbanmove.com", users.get(0).email().value());
        assertEquals("Laura Santana", users.get(0).fullName().value());
        assertEquals(RoleSet.of(Role.USER), users.get(0).roles());

        assertEquals("usr-demo-tech", users.get(1).userId().value());
        assertEquals(RoleSet.of(Role.MAINTENANCE), users.get(1).roles());

        assertEquals("usr-demo-admin", users.get(2).userId().value());
        assertEquals(RoleSet.of(Role.ADMIN), users.get(2).roles());
    }

    @Test
    void rejectsSeedFileContainingPasswords(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("bad-users.json");
        Files.writeString(file, """
                [
                  {
                    "userId": "usr-demo-user",
                    "email": "user@urbanmove.com",
                    "fullName": "Laura Santana",
                    "roles": ["user"],
                    "password": "NeverStorePasswordsInJson!"
                  }
                ]
                """);

        JsonUserSeedSource source = new JsonUserSeedSource(file.toString(), json);
        assertThrows(IllegalArgumentException.class, source::load);
    }
}
