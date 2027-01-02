/** Los flujos del trayecto conectados entre sí como en la app, con los servicios sustituidos por funciones falsas. */
import { vi } from 'vitest';
import { ActiveTrip } from '../../src/application/activeTrip';
import { ApiError, CancelledError } from '../../src/application/apiError';
import { ExpectedTrip } from '../../src/application/expectedTrip';
import { FleetWorkflow } from '../../src/application/fleetWorkflow';
import { IdempotentActions } from '../../src/application/idempotentActions';
import type { PendingTrip, PendingTripStore, RequestOptions } from '../../src/application/ports/devicePorts';
import type { AvailableVehicles, ReservationReader, ReservationWriter, RideReader, RideWriter } from '../../src/application/ports/tripPorts';
import { problemFrom } from '../../src/application/problem';
import { ReservationWorkflow } from '../../src/application/reservationWorkflow';
import { RideWorkflow } from '../../src/application/rideWorkflow';
import { VehicleClaims } from '../../src/application/vehicleClaims';
import type { Reservation } from '../../src/domain/reservation';
import type { Ride } from '../../src/domain/ride';
import { ManualTime, sequence, settle } from '../doubles';
import { activeReservation, activeRide, CORRELATION_ID, page, vehicle } from '../fixtures';

export function failure(status: number, slug: string, extra: Record<string, unknown> = {}): ApiError {
  return new ApiError({ status, problem: problemFrom(status, { type: `/problems/${slug}`, ...extra }), correlationId: CORRELATION_ID });
}

export const timeout = () => ApiError.network(CORRELATION_ID, 'timeout');

/** El primer intento se queda sin respuesta y el cliente lo corta; el segundo recibe este rechazo. */
export const refusedAfterACut = (slug: string) => async () => Promise.reject(failure(409, slug).afterLostAttempt());

/** Una petición que no termina hasta que se aborta su señal; si no la lleva, no termina nunca. */
export const untilAborted = (...args: unknown[]) =>
  new Promise<never>((_resolve, reject) => {
    const { signal } = (args.at(-1) ?? {}) as RequestOptions;
    signal?.addEventListener('abort', () => reject(new CancelledError()));
  });

/** Sale de la pantalla con el trabajo a medias; falla, en vez de quedarse esperando, si el trabajo no se entera. */
export async function leaveDuring<T>(work: (signal: AbortSignal) => Promise<T>): Promise<T | 'still running'> {
  const screen = new AbortController();
  const running = work(screen.signal);
  running.catch(() => undefined);
  await settle();
  screen.abort();
  return Promise.race([running, settle().then(() => 'still running' as const)]);
}

/** Como el del navegador: guarda texto, así que un plazo infinito se perdería. */
function pendingTripStore(): PendingTripStore {
  const saved = new Map<string, string>();
  return {
    load: (userId) => JSON.parse(saved.get(userId) ?? 'null') as PendingTrip | null,
    save: (pending) => void saved.set(pending.userId, JSON.stringify(pending)),
    clear: (userId) => void saved.delete(userId),
  };
}

export function tripWorld({ time = new ManualTime(), pending = pendingTripStore() } = {}) {
  const rides = {
    list: vi.fn<RideReader['list']>(async () => page<Ride>([])),
    byId: vi.fn<RideReader['byId']>(async () => activeRide()),
    start: vi.fn<RideWriter['start']>(async () => activeRide()),
    finish: vi.fn<RideWriter['finish']>(),
  };
  const reservations = {
    list: vi.fn<ReservationReader['list']>(async () => page<Reservation>([])),
    byId: vi.fn<ReservationReader['byId']>(async () => activeReservation()),
    create: vi.fn<ReservationWriter['create']>(async () => activeReservation()),
    cancel: vi.fn<ReservationWriter['cancel']>(),
  };
  const vehicles = { search: vi.fn<AvailableVehicles['search']>(async () => page([vehicle()])) };
  const actions = new IdempotentActions(sequence());
  const trips = new ActiveTrip({ rides, reservations, actions, scheduler: time });
  const fleet = new FleetWorkflow({ vehicles, trips, clock: time });
  const expected = new ExpectedTrip({ trips, pending, clock: time, scheduler: time });
  const claims = new VehicleClaims({ trips, expected, fleet });
  return {
    time,
    rides,
    reservations,
    vehicles,
    trips,
    fleet,
    pending,
    expected,
    reservationWorkflow: new ReservationWorkflow({ reservations, claims, trips, actions, clock: time, scheduler: time }),
    rideWorkflow: new RideWorkflow({ rides, claims, trips, actions, scheduler: time }),
  };
}

/** Resultado de una promesa que solo termina si avanza el reloj; comprueba que no queda nada programado. */
export async function after<T>(time: ManualTime, ms: number, work: Promise<T>): Promise<T> {
  const settled = work.then(
    (value) => ({ value }),
    (error: unknown) => ({ error }),
  );
  await time.advance(ms);
  const result = await Promise.race([settled, Promise.resolve('still waiting' as const)]);
  if (result === 'still waiting') {
    throw new Error(`Still waiting after ${ms} ms`);
  }
  if ('error' in result) {
    throw result.error;
  }
  return result.value;
}
