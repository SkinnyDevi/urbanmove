package com.urbanmove.identity.infrastructure.in.http;

import com.urbanmove.identity.infrastructure.in.http.access.HttpRole;
import com.urbanmove.identity.infrastructure.in.http.endpoint.AuthenticateUserHandler;
import com.urbanmove.identity.infrastructure.in.http.endpoint.DeleteCurrentUserHandler;
import com.urbanmove.identity.infrastructure.in.http.endpoint.GetCurrentUserHandler;
import com.urbanmove.identity.infrastructure.in.http.endpoint.GetUserHandler;
import com.urbanmove.identity.infrastructure.in.http.endpoint.ListUsersHandler;
import com.urbanmove.identity.infrastructure.in.http.endpoint.RegisterUserHandler;
import com.urbanmove.identity.infrastructure.in.http.endpoint.UpdateUserRolesHandler;
import io.javalin.config.JavalinConfig;

/** Rutas de `identity`: qué handler atiende cada URL y con qué roles; sin roles, la ruta es pública. */
public record IdentityRoutes(
        RegisterUserHandler registerUser,
        AuthenticateUserHandler authenticateUser,
        GetCurrentUserHandler getCurrentUser,
        DeleteCurrentUserHandler deleteCurrentUser,
        ListUsersHandler listUsers,
        GetUserHandler getUser,
        UpdateUserRolesHandler updateUserRoles) {

    void register(JavalinConfig config) {
        config.routes.post("/auth/register", registerUser);
        config.routes.post("/auth/login", authenticateUser);
        config.routes.get("/auth/me", getCurrentUser, HttpRole.USER, HttpRole.MAINTENANCE, HttpRole.ADMIN);
        config.routes.delete("/auth/me", deleteCurrentUser, HttpRole.HUMAN_USER);
        config.routes.get("/users", listUsers, HttpRole.HUMAN_ADMIN);
        config.routes.get("/users/{userId}", getUser, HttpRole.HUMAN_ADMIN);
        config.routes.put("/users/{userId}/roles", updateUserRoles, HttpRole.HUMAN_ADMIN);
    }
}
