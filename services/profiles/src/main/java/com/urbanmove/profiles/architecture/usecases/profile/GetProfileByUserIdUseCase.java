package com.urbanmove.profiles.architecture.usecases.profile;

import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.ports.in.profile.GetProfileByUserId;
import com.urbanmove.profiles.architecture.ports.out.Lookup;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileReader;
import java.util.Objects;

/** Caso de uso: consultar cualquier perfil por userId restringido a administradores humanos. */
public final class GetProfileByUserIdUseCase implements GetProfileByUserId {

    private final ProfileReader profileReader;

    public GetProfileByUserIdUseCase(ProfileReader profileReader) {
        this.profileReader = Objects.requireNonNull(profileReader, "profileReader");
    }

    @Override
    public Result execute(Query query) {
        if (!query.caller().isHumanAdmin()) {
            return new Result.Forbidden();
        }
        return switch (profileReader.findById(query.targetUserId())) {
            case Lookup.Found<Profile>(Profile profile) -> new Result.Found(profile);
            case Lookup.NotFound<Profile> ignored -> new Result.NotFound();
        };
    }
}
