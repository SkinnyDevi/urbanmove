package com.urbanmove.profiles.architecture.ports.in.events;

import com.urbanmove.profiles.architecture.model.profile.EmailAddress;
import com.urbanmove.profiles.architecture.model.profile.FullName;
import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.UserId;

import java.util.UUID;

/** Puerto de entrada: proyectar de forma idempotente el evento UserRegistered. */
public interface ApplyUserRegistered {

    Result execute(Command command);

    /** Datos mínimos del evento UserRegistered para inicializar el perfil. */
    record Command(UUID eventId, UserId userId, EmailAddress email, FullName fullName) {
    }

    /** Resultado cerrado de procesar un evento UserRegistered. */
    sealed interface Result
            permits Result.Applied,
                    Result.Duplicate,
                    Result.AlreadyExists,
                    Result.IgnoredDeleted {

        /** Perfil inicial creado a partir del evento. */
        record Applied(Profile.Active profile) implements Result {
        }

        /** Evento duplicado ya procesado previamente. */
        record Duplicate() implements Result {
        }

        /** Ya existía un perfil activo y no se sobrescribieron sus datos. */
        record AlreadyExists() implements Result {
        }

        /** Ya existía una lápida DELETED y no se resucitaron datos personales. */
        record IgnoredDeleted() implements Result {
        }
    }
}
