package com.urbanmove.profiles.architecture.ports.in.profile;

import com.urbanmove.profiles.architecture.model.access.Caller;
import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.UserId;

/** Puerto de entrada: consultar cualquier perfil por userId como administrador humano. */
public interface GetProfileByUserId {

    Result execute(Query query);

    /** Consulta de auditoría de un perfil concreto por su userId. */
    record Query(Caller caller, UserId targetUserId) {
    }

    /** Resultado cerrado de consultar un perfil por userId. */
    sealed interface Result permits Result.Found, Result.NotFound, Result.Forbidden {

        /** Perfil encontrado (Active o Deleted). */
        record Found(Profile profile) implements Result {
        }

        /** No existe ningún perfil para el userId solicitado. */
        record NotFound() implements Result {
        }

        /** El invocador no es un administrador humano. */
        record Forbidden() implements Result {
        }
    }
}
