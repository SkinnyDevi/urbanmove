/**
 * Baja de la cuenta. El perfil se borra siempre antes que la cuenta, y una marca guardada en el dispositivo permite terminarla
 * si se queda a medias. Todos los pasos se pueden repetir: los dos borrados responden 204 aunque ya estuvieran hechos.
 */
import type { Session } from '../domain/session';
import type { ActiveTrip } from './activeTrip';
import { ApiError, UserFacingError } from './apiError';
import type { AccountCloser, AdminDirectory, ProfileEraser, ProfileReader } from './ports/accountPorts';
import type { ClosureMarks, RequestOptions } from './ports/devicePorts';
import type { SessionManager } from './sessionManager';

export type ClosureResult =
  | { kind: 'closed' }
  /** Hay que terminar antes el viaje. */
  | { kind: 'riding' }
  /** Es la última cuenta administradora activa. `correlationId` viene si lo ha dicho identity al intentar cerrarla. */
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
}

const MAX_TRIP_CHECKS = 3;
/** Una reserva que acabó así no se ha convertido en viaje. */
const ENDED_WITHOUT_RIDE = ['CANCELLED', 'EXPIRED'];

export class ClosureWorkflow {
  constructor(private readonly deps: ClosureDependencies) {}

  /** La baja empezó y no consta que terminara. */
  isPending(userId: string): boolean {
    return this.deps.marks.isMarked(userId);
  }

  /** Empieza la baja o la termina, según lo que falte. */
  async close({ userId, roles }: Session, options: ClosureOptions = {}): Promise<ClosureResult> {
    const { marks, profiles } = this.deps;
    if (await this.isRiding(userId, options)) {
      // Con la marca puesta no se puede salir de esta pantalla, y hay que llegar a la del viaje para terminarlo.
      marks.clear(userId);
      return { kind: 'riding' };
    }
    if (roles.includes('admin') && !(await this.hasAnotherAdmin(userId, options))) {
      return { kind: 'last-admin', profileErased: !(await this.keepAccount(userId, options)) };
    }
    marks.mark(userId);
    await profiles.eraseMine(options);
    options.onStep?.('profile-erased');
    return this.closeAccount(userId, options);
  }

  /** Deja la baja si el perfil sigue ahí; false si ya está borrado, y entonces solo queda terminarla. */
  async keepAccount(userId: string, options: RequestOptions = {}): Promise<boolean> {
    try {
      await this.deps.profiles.mine(options);
    } catch (error) {
      if (error instanceof ApiError && error.status === 404) {
        return false;
      }
      throw error;
    }
    this.deps.marks.clear(userId);
    return true;
  }

  private async closeAccount(userId: string, options: ClosureOptions): Promise<ClosureResult> {
    const { accounts, marks, session } = this.deps;
    try {
      await accounts.closeMine(options);
    } catch (error) {
      if (error instanceof ApiError && error.problem.kind === 'last-admin') {
        return { kind: 'last-admin', profileErased: true, correlationId: error.correlationId };
      }
      throw error;
    }
    marks.clear(userId);
    session.close('account-closed');
    return { kind: 'closed' };
  }

  /** Cancela la reserva que haya y vuelve a mirar, porque entretanto puede haber empezado el viaje. */
  private async isRiding(userId: string, { signal, onStep }: ClosureOptions): Promise<boolean> {
    const { activeTrip } = this.deps;
    for (let check = 0; check < MAX_TRIP_CHECKS; check++) {
      const trip = await activeTrip.current(userId, { signal });
      if (trip.kind !== 'reserved') {
        return trip.kind === 'riding';
      }
      const result = await activeTrip.cancel(trip.reservation.reservationId, undefined, { signal });
      if (result.kind === 'cancelled') {
        onStep?.('reservation-cancelled');
      } else if (!ENDED_WITHOUT_RIDE.includes(result.currentState ?? '') && (await this.becameRide(userId, { signal }))) {
        return true;
      }
    }
    throw new UserFacingError('No se ha podido comprobar si tienes un viaje o una reserva en curso. Inténtalo de nuevo.');
  }

  /** El listado tarda unos segundos en mostrar un viaje recién empezado: una sola consulta diría que no lo hay. */
  private async becameRide(userId: string, options: RequestOptions): Promise<boolean> {
    const ride = await this.deps.activeTrip.awaitRide(userId, options);
    if (ride) {
      this.deps.activeTrip.record({ kind: 'riding', ride });
    }
    return ride !== null;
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
