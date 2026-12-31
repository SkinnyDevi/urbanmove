/** Busca el perfil propio, esperando a que exista si la cuenta se acaba de crear. */
import type { Profile } from '../domain/profile';
import { ApiError } from './apiError';
import type { ProfileReader } from './ports/accountPorts';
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

export interface FinderDependencies {
  profiles: ProfileReader;
  scheduler: Scheduler;
}

/** 15 s en total: identity reintenta cada 5 s los eventos que no pudo publicar, así que cubre un par de intentos. */
const PREPARING_PAUSES_MS = [1000, 2000, 3000, 4000, 5000];

export class ProfileFinder {
  constructor(private readonly deps: FinderDependencies) {}

  async find({ signal, onPreparing }: LookupOptions = {}): Promise<ProfileLookup> {
    for (const [attempt, pause] of PREPARING_PAUSES_MS.entries()) {
      const profile = await this.read({ signal });
      if (profile) {
        return { kind: 'found', profile };
      }
      if (attempt === 0) {
        onPreparing?.();
      }
      await sleep(this.deps.scheduler, pause, signal);
    }
    const profile = await this.read({ signal });
    return profile ? { kind: 'found', profile } : { kind: 'missing' };
  }

  private async read(options: RequestOptions): Promise<Profile | null> {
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
