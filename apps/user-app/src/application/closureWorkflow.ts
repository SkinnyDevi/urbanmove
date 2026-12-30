/**
 * Baja de la cuenta. El perfil se borra siempre antes que la cuenta, y una marca guardada en el dispositivo permite terminarla
 * si se queda a medias. Todos los pasos se pueden repetir: los dos borrados responden 204 aunque ya estuvieran hechos.
 */
import type { Session } from '../domain/session';
import type { ActiveTrip, CurrentTrip } from './activeTrip';
import { ApiError, UserFacingError } from './apiError';
import type { AccountCloser, AdminDirectory, ProfileEraser, ProfileReader } from './ports/accountPorts';
import type { ClosureMarks, RequestOptions, Scheduler } from './ports/devicePorts';
import type { SessionManager } from './sessionManager';
import { sleep } from './waiting';

export type ClosureResult =
  | { kind: 'closed' }
  /** Hay que terminar antes el viaje. */
  | { kind: 'riding' }
  /**
   * Es la última cuenta administradora activa. Si lo dice identity al intentar cerrarla, el perfil ya se ha borrado y viene
   * `correlationId`; si se ve antes, en este intento no se ha tocado nada.
   */
  | { kind: 'last-admin'; profileErased: boolean; correlationId?: string };

export type ClosureStep = 'reservation-cancelled' | 'profile-erased';

export interface ClosureOptions extends RequestOptions {
  /** Un paso ha terminado bien. */
  onStep?(step: ClosureStep): void;
}

export interface ClosureDependencies {
  activeTrip: Pick<ActiveTrip, 'current' | 'cancel' | 'awaitRide' | 'record'>;
  accounts: AccountCloser & AdminDirectory;
  profiles: ProfileEraser & ProfileReader;
  marks: ClosureMarks;
  session: Pick<SessionManager, 'close'>;
  scheduler: Scheduler;
}

const MAX_CANCELLATIONS = 3;
const LATE_ERASURE_MS = 5000;

export class ClosureWorkflow {
  constructor(private readonly deps: ClosureDependencies) {}

  /** La baja empezó y no consta que terminara. */
  isPending(userId: string): boolean {
    return this.deps.marks.isMarked(userId);
  }

  /**
   * Empieza la baja o la termina, según lo que falte. El viaje se mira lo primero, porque también una última administradora
   * tiene que poder terminarlo; la reserva se cancela al final, cuando ya se sabe que nada más impide la baja.
   */
  async close({ userId, roles }: Session, options: ClosureOptions = {}): Promise<ClosureResult> {
    const trip = await this.deps.activeTrip.current(userId, { signal: options.signal });
    if (trip.kind !== 'riding' && roles.includes('admin') && !(await this.hasAnotherAdmin(userId, options))) {
      return { kind: 'last-admin', profileErased: false };
    }
    if ((await this.releaseReservation(userId, trip, options)) === 'riding') {
      return { kind: 'riding' };
    }
    await this.eraseProfile(userId, options);
    return this.closeAccount(userId, options);
  }

  /**
   * Deja la baja si el perfil sigue ahí; si no aparece devuelve false, y solo queda terminarla. Se mira dos veces porque un
   * borrado que se cortó sin respuesta se puede aplicar un poco después.
   */
  async abandon(userId: string, options: RequestOptions = {}): Promise<boolean> {
    const { marks, scheduler } = this.deps;
    if (!(await this.hasProfile(options))) {
      return false;
    }
    await sleep(scheduler, LATE_ERASURE_MS, options.signal);
    if (!(await this.hasProfile(options))) {
      return false;
    }
    marks.clear(userId);
    return true;
  }

  private async hasProfile(options: RequestOptions): Promise<boolean> {
    try {
      await this.deps.profiles.mine(options);
      return true;
    } catch (error) {
      if (error instanceof ApiError && error.status === 404) {
        return false;
      }
      throw error;
    }
  }

  private async eraseProfile(userId: string, options: ClosureOptions): Promise<void> {
    const { marks, profiles } = this.deps;
    const wasPending = this.isPending(userId);
    marks.mark(userId);
    try {
      await profiles.eraseMine(options);
    } catch (error) {
      // Rechazado con seguridad no hay nada a medias; si ya lo había, o no se sabe si se ha borrado, sigue pendiente.
      if (!wasPending && error instanceof ApiError && !error.isTransient()) {
        marks.clear(userId);
      }
      throw error;
    }
    // Otra pestaña ha podido quitarla entretanto, y ahora ya no hay vuelta atrás.
    marks.mark(userId);
    options.onStep?.('profile-erased');
  }

  private async closeAccount(userId: string, options: ClosureOptions): Promise<ClosureResult> {
    const { accounts, marks, session } = this.deps;
    try {
      await accounts.closeMine(options);
    } catch (error) {
      if (error instanceof ApiError && error.problem.kind === 'last-admin') {
        return { kind: 'last-admin', profileErased: true, correlationId: error.correlationId };
      }
      // Según el contrato, 404 es que la cuenta no existe: no queda nada que cerrar.
      if (!(error instanceof ApiError && error.status === 404)) {
        throw error;
      }
    }
    marks.clear(userId);
    session.close('account-closed');
    return { kind: 'closed' };
  }

  /** Cancela la reserva que haya. Devuelve `riding` si hay un viaje, que también puede haber empezado entretanto. */
  private async releaseReservation(userId: string, found: CurrentTrip, { signal, onStep }: ClosureOptions): Promise<'riding' | 'none'> {
    const { activeTrip } = this.deps;
    let trip = found;
    for (let attempt = 0; trip.kind === 'reserved'; attempt++) {
      if (attempt === MAX_CANCELLATIONS) {
        throw new UserFacingError('No se ha podido cancelar tu reserva. Inténtalo de nuevo.');
      }
      const { kind } = await activeTrip.cancel(trip.reservation.reservationId, undefined, { signal });
      if (kind === 'cancelled') {
        onStep?.('reservation-cancelled');
      } else {
        await this.awaitStartedRide(userId, { signal });
      }
      trip = await activeTrip.current(userId, { signal });
    }
    return trip.kind;
  }

  /**
   * Una reserva que ya no está activa puede haber acabado por un viaje, y no solo si consta como convertida: uno en otro
   * vehículo la cancela o la da por caducada. El listado tarda en mostrarlo; anotado, `current` ya lo busca por su id.
   */
  private async awaitStartedRide(userId: string, options: RequestOptions): Promise<void> {
    const ride = await this.deps.activeTrip.awaitRide(userId, options);
    if (ride) {
      this.deps.activeTrip.record({ kind: 'riding', ride });
    }
  }

  private async hasAnotherAdmin(userId: string, { signal }: RequestOptions): Promise<boolean> {
    let cursor: string | undefined;
    do {
      const { items, nextCursor } = await this.deps.accounts.activeAdmins(cursor, { signal });
      if (items.some((account) => account.userId !== userId)) {
        return true;
      }
      cursor = nextCursor ?? undefined;
    } while (cursor !== undefined);
    return false;
  }
}
