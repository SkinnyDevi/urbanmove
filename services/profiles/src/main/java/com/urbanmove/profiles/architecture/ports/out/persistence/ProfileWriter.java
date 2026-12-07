package com.urbanmove.profiles.architecture.ports.out.persistence;

import com.urbanmove.profiles.architecture.model.profile.Profile;

import java.time.Instant;
import java.util.UUID;

/** Puerto de salida de escritura condicional y transaccional de perfiles. */
public interface ProfileWriter {

    UpdateOutcome update(Profile.Active updated, long expectedVersion);

    DeleteActiveOutcome deleteActive(Profile.Deleted deleted, long expectedVersion);

    CreateTombstoneOutcome createTombstone(Profile.Deleted tombstone);

    CreateFromEventOutcome createFromEvent(Profile.Active profile, UUID eventId, Instant processedAt);

    /** Resultado de actualizar un perfil activo con bloqueo optimista. */
    sealed interface UpdateOutcome
            permits UpdateOutcome.Updated, UpdateOutcome.ConcurrentUpdate, UpdateOutcome.NotFound {

        /** La actualización se persistió correctamente. */
        record Updated() implements UpdateOutcome {
        }

        /** La versión almacenada ya no coincide con la versión esperada. */
        record ConcurrentUpdate() implements UpdateOutcome {
        }

        /** No existe ningún perfil persistido para el usuario. */
        record NotFound() implements UpdateOutcome {
        }
    }

    /** Resultado de persistir la baja lógica de un perfil activo. */
    sealed interface DeleteActiveOutcome
            permits DeleteActiveOutcome.Deleted, DeleteActiveOutcome.ConcurrentUpdate {

        /** La baja lógica se persistió correctamente. */
        record Deleted() implements DeleteActiveOutcome {
        }

        /** El perfil cambió en paralelo antes de aplicar la baja. */
        record ConcurrentUpdate() implements DeleteActiveOutcome {
        }
    }

    /** Resultado de insertar una lápida DELETED condicional. */
    sealed interface CreateTombstoneOutcome
            permits CreateTombstoneOutcome.Created, CreateTombstoneOutcome.AlreadyExists {

        /** La lápida se creó correctamente. */
        record Created() implements CreateTombstoneOutcome {
        }

        /** Ya existía un registro previo para ese usuario. */
        record AlreadyExists() implements CreateTombstoneOutcome {
        }
    }

    /** Resultado de proyectar UserRegistered y marcar el evento atómicamente. */
    sealed interface CreateFromEventOutcome
            permits CreateFromEventOutcome.Created,
                    CreateFromEventOutcome.DuplicateEvent,
                    CreateFromEventOutcome.ProfileAlreadyExists {

        /** El perfil se creó y el evento quedó registrado en la misma transacción. */
        record Created() implements CreateFromEventOutcome {
        }

        /** El eventId ya había sido procesado previamente. */
        record DuplicateEvent() implements CreateFromEventOutcome {
        }

        /** Ya existía un perfil (activo o lápida) para ese usuario. */
        record ProfileAlreadyExists() implements CreateFromEventOutcome {
        }
    }
}
