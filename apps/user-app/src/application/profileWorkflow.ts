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
  /** El perfil todavía no existe y se va a esperar por él. */
  onPreparing?(): void;
}

/** Cuando no se ha guardado, `draft` es lo que debe quedar en el formulario: lo escrito sobre el perfil recién leído. */
interface Unsaved {
  profile: Profile;
  draft: EditableProfile;
  reason: ApiError;
}

export type SaveResult =
  | { kind: 'saved'; profile: Profile }
  | { kind: 'unchanged' }
  /** Alguien guardó antes desde otro sitio. */
  | ({ kind: 'conflict' } & Unsaved)
  /** No hubo respuesta clara y, al comprobarlo, los cambios no estaban. */
  | ({ kind: 'not-saved' } & Unsaved);

export interface ProfileDependencies {
  profiles: ProfileReader & ProfileEditor;
  scheduler: Scheduler;
}

/** 15 s en total: identity reintenta cada 5 s los eventos que no pudo publicar, así que cubre un par de intentos. */
const PREPARING_PAUSES_MS = [1000, 2000, 3000, 4000, 5000];

export class ProfileWorkflow {
  constructor(private readonly deps: ProfileDependencies) {}

  async load({ signal, onPreparing }: LookupOptions = {}): Promise<ProfileLookup> {
    for (const pause of PREPARING_PAUSES_MS) {
      const profile = await this.find({ signal });
      if (profile) {
        return { kind: 'found', profile };
      }
      onPreparing?.();
      await sleep(this.deps.scheduler, pause, signal);
    }
    const profile = await this.find({ signal });
    return profile ? { kind: 'found', profile } : { kind: 'missing' };
  }

  /** `current` es el perfil que se estaba editando: de él salen los cambios y la versión. */
  async save(current: Profile, desired: EditableProfile, options: RequestOptions = {}): Promise<SaveResult> {
    const changes = changesBetween(current, desired);
    if (Object.keys(changes).length === 0) {
      return { kind: 'unchanged' };
    }
    try {
      return { kind: 'saved', profile: await this.deps.profiles.update({ ...changes, version: current.version }, options) };
    } catch (error) {
      if (error instanceof ApiError && (isConflict(error) || error.isTransient())) {
        return this.checkAfter(error, changes, options);
      }
      throw error;
    }
  }

  /** También un conflicto puede ser un éxito: el del intento anterior, cuya respuesta se perdió. */
  private async checkAfter(reason: ApiError, changes: ProfileChanges, options: RequestOptions): Promise<SaveResult> {
    const profile = await this.reload(reason, options);
    const draft = { ...editable(profile), ...changes };
    if (Object.keys(changesBetween(profile, draft)).length === 0) {
      return { kind: 'saved', profile };
    }
    return { kind: isConflict(reason) ? 'conflict' : 'not-saved', profile, draft, reason };
  }

  /** Si tampoco se puede leer, lo que importa contar es que no se ha guardado; salvo que ya no haya a quién contárselo. */
  private async reload(reason: ApiError, options: RequestOptions): Promise<Profile> {
    try {
      return await this.deps.profiles.mine(options);
    } catch (error) {
      throw error instanceof ApiError && !error.closedSession ? reason : error;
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

function isConflict(error: ApiError): boolean {
  return error.problem.kind === 'concurrent-update';
}
