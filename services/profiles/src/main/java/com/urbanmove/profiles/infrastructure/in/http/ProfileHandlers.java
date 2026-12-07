package com.urbanmove.profiles.infrastructure.in.http;

import com.urbanmove.profiles.architecture.model.access.Caller;
import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.model.profile.ZoneId;
import com.urbanmove.profiles.architecture.ports.in.profile.DeleteMyProfile;
import com.urbanmove.profiles.architecture.ports.in.profile.GetMyProfile;
import com.urbanmove.profiles.architecture.ports.in.profile.GetProfileByUserId;
import com.urbanmove.profiles.architecture.ports.in.profile.UpdateMyProfile;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Manejadores HTTP de perfiles que delegan exclusivamente en los puertos de entrada. */
public final class ProfileHandlers {

    private static final Logger log = LoggerFactory.getLogger(ProfileHandlers.class);

    private final GetMyProfile getMyProfile;
    private final UpdateMyProfile updateMyProfile;
    private final DeleteMyProfile deleteMyProfile;
    private final GetProfileByUserId getProfileByUserId;
    private final RequestParser parser;

    public ProfileHandlers(
            GetMyProfile getMyProfile,
            UpdateMyProfile updateMyProfile,
            DeleteMyProfile deleteMyProfile,
            GetProfileByUserId getProfileByUserId,
            RequestParser parser) {
        this.getMyProfile = Objects.requireNonNull(getMyProfile, "getMyProfile");
        this.updateMyProfile = Objects.requireNonNull(updateMyProfile, "updateMyProfile");
        this.deleteMyProfile = Objects.requireNonNull(deleteMyProfile, "deleteMyProfile");
        this.getProfileByUserId = Objects.requireNonNull(getProfileByUserId, "getProfileByUserId");
        this.parser = Objects.requireNonNull(parser, "parser");
    }

    public void getMyProfile(Context ctx) {
        Caller caller = ProfilesHttpApi.caller(ctx);
        switch (getMyProfile.execute(new GetMyProfile.Query(caller))) {
            case GetMyProfile.Result.Found(Profile.Active profile) ->
                    ctx.status(HttpStatus.OK).json(ProfileResponse.from(profile));
            case GetMyProfile.Result.NotFound ignored ->
                    throw ApiProblem.notFound("Active profile not found.");
            case GetMyProfile.Result.Forbidden ignored ->
                    throw ApiProblem.forbidden();
        }
    }

    public void updateMyProfile(Context ctx) {
        Caller caller = ProfilesHttpApi.caller(ctx);
        RequestParser.ParsedUpdate parsed = parser.parseUpdate(ctx.body());
        UpdateMyProfile.Command command =
                new UpdateMyProfile.Command(caller, parsed.expectedVersion(), parsed.patch());
        switch (updateMyProfile.execute(command)) {
            case UpdateMyProfile.Result.Updated(Profile.Active profile) -> {
                log.atInfo()
                        .addKeyValue("userId", profile.userId().value())
                        .addKeyValue("version", profile.version())
                        .log("Profile updated");
                ctx.status(HttpStatus.OK).json(ProfileResponse.from(profile));
            }
            case UpdateMyProfile.Result.NotFound ignored ->
                    throw ApiProblem.notFound("Profile not found.");
            case UpdateMyProfile.Result.Forbidden ignored ->
                    throw ApiProblem.forbidden();
            case UpdateMyProfile.Result.InvalidState(
                    Profile current, Profile.Action action, String reason) -> {
                String currentState = ProfileResponse.statusOf(current);
                log.atInfo()
                        .addKeyValue("currentState", currentState)
                        .addKeyValue("action", action.name())
                        .log("Invalid state transition rejected");
                throw ApiProblem.invalidStateTransition(currentState, action.name(), reason);
            }
            case UpdateMyProfile.Result.ConcurrentUpdate ignored ->
                    throw ApiProblem.concurrentUpdate(
                            "Profile version does not match the current persisted version; reload the profile and retry.");
            case UpdateMyProfile.Result.UnknownZone(ZoneId zoneId) ->
                    throw ApiProblem.validation("homeZoneId", "Zone '" + zoneId.value() + "' does not exist");
            case UpdateMyProfile.Result.ZonesUnavailable ignored ->
                    throw ApiProblem.dependencyUnavailable(
                            "The zones service did not respond after retries; retry the request with the same version.");
        }
    }

    public void deleteMyProfile(Context ctx) {
        Caller caller = ProfilesHttpApi.caller(ctx);
        switch (deleteMyProfile.execute(new DeleteMyProfile.Command(caller))) {
            case DeleteMyProfile.Result.Deleted ignored -> {
                log.info("Profile logically deleted");
                ctx.status(HttpStatus.NO_CONTENT);
            }
            case DeleteMyProfile.Result.AlreadyDeleted ignored -> {
                log.info("Profile was already deleted");
                ctx.status(HttpStatus.NO_CONTENT);
            }
            case DeleteMyProfile.Result.TombstoneCreated ignored -> {
                log.info("Deleted profile tombstone created before UserRegistered");
                ctx.status(HttpStatus.NO_CONTENT);
            }
            case DeleteMyProfile.Result.Forbidden ignored ->
                    throw ApiProblem.forbidden();
        }
    }

    public void getProfileByUserId(Context ctx) {
        Caller caller = ProfilesHttpApi.caller(ctx);
        UserId targetUserId = parser.parseUserIdPath(ctx.pathParam("userId"));
        switch (getProfileByUserId.execute(new GetProfileByUserId.Query(caller, targetUserId))) {
            case GetProfileByUserId.Result.Found(Profile profile) ->
                    ctx.status(HttpStatus.OK).json(ProfileResponse.from(profile));
            case GetProfileByUserId.Result.NotFound ignored ->
                    throw ApiProblem.notFound("Profile not found for user " + targetUserId.value() + ".");
            case GetProfileByUserId.Result.Forbidden ignored ->
                    throw ApiProblem.forbidden();
        }
    }
}
