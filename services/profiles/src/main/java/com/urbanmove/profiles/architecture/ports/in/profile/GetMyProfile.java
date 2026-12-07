package com.urbanmove.profiles.architecture.ports.in.profile;

import com.urbanmove.profiles.architecture.model.access.Caller;
import com.urbanmove.profiles.architecture.model.profile.Profile;

/** Puerto de entrada: consultar el perfil activo del usuario autenticado. */
public interface GetMyProfile {

    Result execute(Query query);

    /** Consulta del perfil propio del invocador. */
    record Query(Caller caller) {
    }

    /** Resultado cerrado de consultar el perfil propio. */
    sealed interface Result permits Result.Found, Result.NotFound, Result.Forbidden {

        /** Perfil activo encontrado. */
        record Found(Profile.Active profile) implements Result {
        }

        /** El perfil aún no ha sido proyectado o ya fue dado de baja lógica. */
        record NotFound() implements Result {
        }

        /** El invocador no es un usuario humano con rol user. */
        record Forbidden() implements Result {
        }
    }
}
