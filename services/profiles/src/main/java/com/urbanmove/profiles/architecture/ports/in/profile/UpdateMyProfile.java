package com.urbanmove.profiles.architecture.ports.in.profile;

import com.urbanmove.profiles.architecture.model.access.Caller;
import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.ProfilePatch;
import com.urbanmove.profiles.architecture.model.profile.ZoneId;

/** Puerto de entrada: actualizar datos personales y preferencias del usuario autenticado. */
public interface UpdateMyProfile {

    Result execute(Command command);

    /** Comando de actualización parcial con versión esperada para bloqueo optimista. */
    record Command(Caller caller, long expectedVersion, ProfilePatch patch) {
    }

    /** Resultado cerrado de actualizar el perfil propio. */
    sealed interface Result
            permits Result.Updated,
                    Result.NotFound,
                    Result.Forbidden,
                    Result.InvalidState,
                    Result.ConcurrentUpdate,
                    Result.UnknownZone,
                    Result.ZonesUnavailable {

        /** Perfil actualizado correctamente con versión incrementada. */
        record Updated(Profile.Active profile) implements Result {
        }

        /** El perfil aún no ha sido proyectado desde UserRegistered. */
        record NotFound() implements Result {
        }

        /** El invocador no es un usuario humano con rol user. */
        record Forbidden() implements Result {
        }

        /** El perfil está en un estado que rechaza la actualización. */
        record InvalidState(Profile current, Profile.Action action, String reason) implements Result {
        }

        /** La versión enviada no coincide con la versión persistida. */
        record ConcurrentUpdate() implements Result {
        }

        /** La zona habitual indicada no existe en el catálogo de zones. */
        record UnknownZone(ZoneId zoneId) implements Result {
        }

        /** El servicio zones no respondió y el perfil permanece sin cambios. */
        record ZonesUnavailable() implements Result {
        }
    }
}
