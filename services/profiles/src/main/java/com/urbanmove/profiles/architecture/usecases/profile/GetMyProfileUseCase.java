package com.urbanmove.profiles.architecture.usecases.profile;

import com.urbanmove.profiles.architecture.model.access.Caller;
import com.urbanmove.profiles.architecture.model.access.Role;
import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.ports.in.profile.GetMyProfile;
import com.urbanmove.profiles.architecture.ports.out.Lookup;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileReader;
import java.util.Objects;

/** Caso de uso: consultar el perfil activo del usuario autenticado. */
public final class GetMyProfileUseCase implements GetMyProfile {

    private final ProfileReader profileReader;

    public GetMyProfileUseCase(ProfileReader profileReader) {
        this.profileReader = Objects.requireNonNull(profileReader, "profileReader");
    }

    @Override
    public Result execute(Query query) {
        if (!(query.caller() instanceof Caller.Human human) || !human.hasRole(Role.USER)) {
            return new Result.Forbidden();
        }
        return switch (profileReader.findById(human.userId())) {
            case Lookup.Found<Profile>(Profile.Active active) -> new Result.Found(active);
            case Lookup.Found<Profile>(Profile.Deleted ignored) -> new Result.NotFound();
            case Lookup.NotFound<Profile> ignored -> new Result.NotFound();
        };
    }
}
