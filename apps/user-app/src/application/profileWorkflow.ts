/** Guardar el perfil propio sin pisar ni perder ningún cambio. */
import { changesBetween, type EditableProfile, type Profile, type ProfileChanges } from '../domain/profile';
import { ApiError, isDoubtful } from './apiError';
import type { ProfileEditor, ProfileReader } from './ports/accountPorts';
import type { RequestOptions } from './ports/devicePorts';

/** Lo que se está editando. */
export interface Editing {
  /** Lo último que se sabe que hay guardado. */
  profile: Profile;
  /** Cambios enviados sin saber si se guardaron: aún se pueden aplicar, mientras no se guarde otra versión. */
  doubtful?: ProfileChanges;
}

/** Cuando no se ha guardado, `draft` es lo que debe quedar en el formulario: lo escrito sobre el perfil recién leído. */
interface Unsaved extends Editing {
  draft: EditableProfile;
}

export type SaveResult =
  | { kind: 'saved'; profile: Profile }
  | { kind: 'unchanged' }
  /** Alguien guardó antes desde otro sitio. */
  | ({ kind: 'conflict'; reason?: ApiError } & Unsaved)
  /** No hubo respuesta clara y no consta que los cambios estén guardados, pero pueden estarlo o llegar a estarlo. */
  | ({ kind: 'unknown'; doubtful: ProfileChanges; reason: ApiError } & Unsaved);

export class ProfileWorkflow {
  constructor(private readonly profiles: ProfileReader & ProfileEditor) {}

  async save({ profile, doubtful = {} }: Editing, desired: EditableProfile, options: RequestOptions = {}): Promise<SaveResult> {
    const typed = changesBetween(profile, desired);
    if (!isEmpty(doubtful)) {
      return this.saveInDoubt({ profile, doubtful }, { ...valuesOf(doubtful, desired), ...typed }, options);
    }
    return isEmpty(typed) ? { kind: 'unchanged' } : this.send(profile, typed, options);
  }

  /**
   * Lo que quedó en duda se envía aunque ya coincida con lo guardado: al subir la versión, el envío anterior deja de poder
   * aplicarse y no pisará después lo que la persona ve ahora.
   */
  private async saveInDoubt(editing: Required<Editing>, changes: ProfileChanges, options: RequestOptions): Promise<SaveResult> {
    let latest: Profile;
    try {
      latest = await this.profiles.mine(options);
    } catch (error) {
      if (error instanceof ApiError && error.isTransient()) {
        // No se ha enviado nada nuevo: la duda sigue siendo la que era.
        return { kind: 'unknown', ...editing, draft: draftOf(editing.profile, changes), reason: error };
      }
      throw error;
    }
    return changedByOthers(editing, latest, changes) ? conflict(latest, changes) : this.send(latest, changes, options);
  }

  private async send(base: Profile, changes: ProfileChanges, options: RequestOptions): Promise<SaveResult> {
    try {
      return { kind: 'saved', profile: await this.profiles.update({ ...changes, version: base.version }, options) };
    } catch (error) {
      if (!isDoubtful(error)) {
        throw error;
      }
      const latest = await this.reread(error, options);
      if (!latest || latest.version === base.version) {
        return { kind: 'unknown', profile: latest ?? base, draft: draftOf(base, changes), doubtful: changes, reason: error };
      }
      // Con otra versión guardada, este envío ya se aplicó o no podrá aplicarse; y se aplica entero, así que una parte no basta.
      const isApplied = isEmpty(changesBetween(latest, draftOf(latest, changes)));
      return isApplied ? { kind: 'saved', profile: latest } : conflict(latest, changes, error);
    }
  }

  /** null si no se puede leer y solo queda la duda; con un conflicto no la hay, y se cuenta tal cual. */
  private async reread(reason: ApiError, options: RequestOptions): Promise<Profile | null> {
    try {
      return await this.profiles.mine(options);
    } catch (error) {
      if (!(error instanceof ApiError) || error.closedSession) {
        throw error;
      }
      if (isConflict(reason)) {
        throw reason;
      }
      return null;
    }
  }
}

export function editable(profile: Profile): EditableProfile {
  const { fullName, phone, preferredVehicleType, homeZoneId, notificationsEnabled } = profile;
  return { fullName, phone, preferredVehicleType, homeZoneId, notificationsEnabled };
}

function conflict(profile: Profile, changes: ProfileChanges, reason?: ApiError): SaveResult {
  return { kind: 'conflict', profile, draft: draftOf(profile, changes), reason };
}

/** Lo que se va a enviar pisaría un valor que la persona no ha visto: ni el que conocía, ni el que dejó en duda, ni el que quiere. */
function changedByOthers({ profile, doubtful }: Required<Editing>, latest: Profile, changes: ProfileChanges): boolean {
  const found = Object.entries(changesBetween(profile, latest));
  return found.some(([name, value]) => {
    const field = name as keyof EditableProfile;
    return field in changes && value !== changes[field] && value !== doubtful[field];
  });
}

function draftOf(profile: Profile, changes: ProfileChanges): EditableProfile {
  return { ...editable(profile), ...changes };
}

/** Los mismos campos, con lo que hay ahora en el formulario. */
function valuesOf(changes: ProfileChanges, desired: EditableProfile): ProfileChanges {
  return Object.fromEntries(Object.entries(desired).filter(([field]) => field in changes));
}

function isEmpty(changes: ProfileChanges): boolean {
  return Object.keys(changes).length === 0;
}

function isConflict(error: ApiError): boolean {
  return error.problem.kind === 'concurrent-update';
}
