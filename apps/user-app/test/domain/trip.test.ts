/** Reglas puras de reserva y viaje: tiempos, estados y datos que se validan antes de enviarlos. */
import { describe, expect, it } from 'vitest';
import {
  cancellationReasonProblem,
  cancelledBySystem,
  isActiveReservation,
  remaining,
} from '../../src/domain/reservation';
import { distanceProblem, elapsed, isActiveRide } from '../../src/domain/ride';
import {
  activeReservation,
  activeRide,
  cancelledReservation,
  convertedReservation,
  expiredReservation,
  finishedRide,
  NOW,
} from '../fixtures';

const at = (offsetMs: number) => new Date(NOW.getTime() + offsetMs).toISOString();

describe('reservation', () => {
  it.each([
    ['ten minutes left', 600_000, 600],
    ['a fraction of a second still counts as one', 1, 1],
    ['exactly now is already expired', 0, 0],
    ['never goes below zero', -5000, 0],
  ])('remaining time: %s', (_name, offset, seconds) => {
    expect(remaining(at(offset), NOW)).toBe(seconds);
  });

  it('only ACTIVE counts as active', () => {
    expect(isActiveReservation(activeReservation())).toBe(true);
    for (const closed of [cancelledReservation(), expiredReservation(), convertedReservation()]) {
      expect(isActiveReservation(closed)).toBe(false);
    }
  });

  it('tells a cancellation made by the system from one made by the user', () => {
    expect(cancelledBySystem(cancelledReservation({ cancellationReason: 'SYSTEM_COMPENSATION: ride started' }))).toBe(true);
    expect(cancelledBySystem(cancelledReservation())).toBe(false);
    expect(cancelledBySystem(activeReservation())).toBe(false);
    expect(cancelledBySystem({ cancellationReason: 'SYSTEM_COMPENSATION: x' })).toBe(true);
  });

  it('accepts a reason of up to 280 characters that is not reserved for the system', () => {
    expect(cancellationReasonProblem('a'.repeat(280))).toBeNull();
    expect(cancellationReasonProblem('a'.repeat(281))).toMatch(/máximo 280/);
    expect(cancellationReasonProblem('   ')).toMatch(/obligatorio/);
    expect(cancellationReasonProblem('SYSTEM_COMPENSATION: x')).toMatch(/reservado/);
    expect(cancellationReasonProblem('  SYSTEM_COMPENSATION: x')).toMatch(/reservado/);
    expect(cancellationReasonProblem(`${'a'.repeat(280)}  `)).toBeNull();
  });
});

describe('ride', () => {
  it('only the ride in progress is active', () => {
    expect(isActiveRide(activeRide())).toBe(true);
    expect(isActiveRide(finishedRide())).toBe(false);
  });

  it('counts whole elapsed seconds and never a negative time', () => {
    expect(elapsed(at(-61_999), NOW)).toBe(61);
    expect(elapsed(at(3000), NOW)).toBe(0);
  });

  it('the distance is a number of kilometres from zero up', () => {
    expect(distanceProblem(0)).toBeNull();
    expect(distanceProblem(6.4)).toBeNull();
    for (const invalid of [-0.1, NaN, Infinity]) {
      expect(distanceProblem(invalid)).toMatch(/mayor o igual que 0/);
    }
  });
});
