/** Ver y editar el perfil propio: espera a que exista tras el alta y nunca pisa ni pierde un cambio al guardar. */
import { changesBetween, type EditableProfile, type Profile, type ProfileChanges } from '../domain/profile';
import { ApiError } from './apiError';
import type { ProfileEditor, ProfileReader } from './ports/accountPorts';
import type { RequestOptions, Scheduler } from './ports/devicePorts';
import { sleep } from './waiting';

export type ProfileLookup =
  | { kind: 'found'; profile: Profile }
  /** Aún no ha llegado el alta desde identity, o el perfil se borró en una baja que quedó a medias: desde aquí no se distinguen. */
  | { kind: 'missing' };

export interface LookupOptions extends RequestOptions {
  /** El perfil todavía no existe y se va a esperar por él. Se llama una sola vez. */
  onPreparing?(): void;
}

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
  reason: ApiError;
}

export type SaveResult =
  | { kind: 'saved'; profile: Profile }
  | { kind: 'unchanged' }
  /** Alguien guardó antes desde otro sitio. */
  | ({ kind: 'conflict' } & Unsaved)
  /** No hubo respuesta clara y no consta que los cambios estén guardados, pero pueden estarlo o llegar a estarlo. */
  | ({ kind: 'unknown'; doubtful: ProfileChanges } & Unsaved);

export interface ProfileDependencies {
  profiles: ProfileReader & ProfileEditor;
  scheduler: Scheduler;
}

/** 15 s en total: identity reintenta cada 5 s los eventos que no pudo publicar, así que cubre un par de intentos. */
const PREPARING_PAUSES_MS = [1000, 2000, 3000, 4000, 5000];

export class ProfileWorkflow {
  constructor(private readonly deps: ProfileDependencies) {}

  async load({ signal, onPreparing }: LookupOptions = {}): Promise<ProfileLookup> {
    for (const [attempt, pause] of PREPARING_PAUSES_MS.entries()) {
      const profile = await this.find({ signal });
      if (profile) {
        return { kind: 'found', profile };
      }
      if (attempt === 0) {
        onPreparing?.();
      }
      await sleep(this.deps.scheduler, pause, signal);
    }
    const profile = await this.find({ signal });
    return profile ? { kind: 'found', profile } : { kind: 'missing' };
  }

  async save({ profile, doubtful = {} }: Editing, desired: EditableProfile, options: RequestOptions = {}): Promise<SaveResult> {
    const typed = changesBetween(profile, desired);
    if (!isEmpty(doubtful)) {
      return this.saveInDoubt(profile, { ...valuesOf(doubtful, desired), ...typed }, options);
    }
    return isEmpty(typed) ? { kind: 'unchanged' } : this.send(profile, typed, options);
  }

  /**
   * Lo que quedó en duda se envía aunque ya coincida con lo guardado: al subir la versión, el envío anterior deja de poder
   * aplicarse y no pisará después lo que la persona ve ahora.
   */
  private async saveInDoubt(known: Profile, changes: ProfileChanges, options: RequestOptions): Promise<SaveResult> {
    let latest: Profile;
    try {
      latest = await this.deps.profiles.mine(options);
    } catch (error) {
      if (error instanceof ApiError && error.isTransient()) {
        return unknown(known, changes, error);
      }
      throw error;
    }
    return this.send(latest, changes, options);
  }

  private async send(base: Profile, changes: ProfileChanges, options: RequestOptions): Promise<SaveResult> {
    try {
      return { kind: 'saved', profile: await this.deps.profiles.update({ ...changes, version: base.version }, options) };
    } catch (error) {
      if (!(error instanceof ApiError) || !(isConflict(error) || error.isTransient())) {
        throw error;
      }
      const latest = await this.reread(error, options);
      if (latest && latest.version !== base.version && isEmpty(changesBetween(latest, draftOf(latest, changes)))) {
        // También un conflicto puede ser un éxito: el del intento anterior, cuya respuesta se perdió.
        return { kind: 'saved', profile: latest };
      }
      if (latest && isConflict(error)) {
        return { kind: 'conflict', profile: latest, draft: draftOf(latest, changes), reason: error };
      }
      return unknown(latest ?? base, changes, error);
    }
  }

  /** null si no se puede leer y solo queda la duda; con un conflicto no la hay, y se cuenta tal cual. */
  private async reread(reason: ApiError, options: RequestOptions): Promise<Profile | null> {
    try {
      return await this.deps.profiles.mine(options);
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

  private async find(options: RequestOptions): Promise<Profile | null> {
    try {
      return await this.deps.profiles.mine(options);
    } catch (error) {
      if (error instanceof ApiError && error.status === 404) {
        return null;
      }
      throw error;
    }
  }
}

export function editable(profile: Profile): EditableProfile {
  const { fullName, phone, preferredVehicleType, homeZoneId, notificationsEnabled } = profile;
  return { fullName, phone, preferredVehicleType, homeZoneId, notificationsEnabled };
}

function unknown(profile: Profile, changes: ProfileChanges, reason: ApiError): SaveResult {
  return { kind: 'unknown', profile, draft: draftOf(profile, changes), doubtful: changes, reason };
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
