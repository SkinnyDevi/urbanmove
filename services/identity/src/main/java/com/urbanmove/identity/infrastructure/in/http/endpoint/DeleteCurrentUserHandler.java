package com.urbanmove.identity.infrastructure.in.http.endpoint;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.ports.in.account.DeleteCurrentUser;
import com.urbanmove.identity.infrastructure.in.http.access.RequestAttributes;
import com.urbanmove.identity.infrastructure.in.http.answer.ApiProblem;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** `DELETE /auth/me`. */
public final class DeleteCurrentUserHandler implements Handler {

    private static final Logger log = LoggerFactory.getLogger(DeleteCurrentUserHandler.class);

    private final DeleteCurrentUser deleteCurrentUser;

    public DeleteCurrentUserHandler(DeleteCurrentUser deleteCurrentUser) {
        this.deleteCurrentUser = Objects.requireNonNull(deleteCurrentUser, "deleteCurrentUser");
    }

    @Override
    public void handle(Context ctx) {
        Caller caller = RequestAttributes.caller(ctx);
        switch (deleteCurrentUser.execute(new DeleteCurrentUser.Command(caller))) {
            case DeleteCurrentUser.Result.Deleted _ -> {
                logDeletion(caller);
                ctx.status(HttpStatus.NO_CONTENT);
            }
            case DeleteCurrentUser.Result.AlreadyDeleted _ -> ctx.status(HttpStatus.NO_CONTENT);
            case DeleteCurrentUser.Result.NotFound _ -> throw ApiProblem.notFound("User account not found.");
            case DeleteCurrentUser.Result.Forbidden _ ->
                    throw ApiProblem.forbidden("Only human users with role 'user' can delete their account.");
            case DeleteCurrentUser.Result.LastAdminCannotBeDeleted _ -> throw ApiProblem.lastAdmin();
        }
    }

    private static void logDeletion(Caller caller) {
        if (caller instanceof Caller.Human human) {
            log.atInfo().addKeyValue("userId", human.userId().value()).log("User account soft-deleted");
        }
    }
}
