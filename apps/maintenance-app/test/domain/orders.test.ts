/** Las acciones que ofrece la app coinciden con las máquinas de estados de maintenance y relocation. */
import { describe, expect, it } from 'vitest';
import { batteryLevel } from '../../src/domain/fleet';
import { maintenanceActions, needsReason, needsZone, type MaintenanceStatus } from '../../src/domain/maintenanceOrder';
import { isOverdue, relocationActions, validMovedVehicles } from '../../src/domain/relocationOrder';
import { maintenanceOrder, relocationOrder } from '../fixtures';

describe('maintenance order actions', () => {
  it.each<[MaintenanceStatus, string[]]>([
    ['PENDING', ['withdraw', 'cancel']],
    ['WITHDRAWN', ['start-charging', 'start-repair', 'mark-ready']],
    ['CHARGING', ['start-repair', 'mark-ready']],
    ['REPAIRING', ['start-charging', 'mark-ready']],
    ['READY_FOR_SERVICE', ['return-to-service']],
    ['RETURNED', []],
    ['CANCELLED', []],
  ])('%s offers %j', (status, expected) => {
    expect(maintenanceActions(maintenanceOrder({ status }))).toEqual(expected);
  });

  it('only returning asks for a zone and only cancelling asks for a reason', () => {
    expect(needsZone('return-to-service')).toBe(true);
    expect(needsZone('withdraw')).toBe(false);
    expect(needsReason('cancel')).toBe(true);
    expect(needsReason('mark-ready')).toBe(false);
  });
});

describe('relocation order actions', () => {
  const me = 'usr-tecnico-01';

  it('anyone can take an unassigned order', () => {
    expect(relocationActions(relocationOrder(), me)).toEqual(['assign']);
  });

  it('only the assignee can start and complete it', () => {
    expect(relocationActions(relocationOrder({ status: 'ASSIGNED', assigneeId: me }), me)).toEqual(['start']);
    expect(relocationActions(relocationOrder({ status: 'ASSIGNED', assigneeId: 'usr-otro' }), me)).toEqual([]);
    expect(relocationActions(relocationOrder({ status: 'IN_PROGRESS', assigneeId: me }), me)).toEqual(['complete']);
    expect(relocationActions(relocationOrder({ status: 'IN_PROGRESS', assigneeId: 'usr-otro' }), me)).toEqual([]);
    expect(relocationActions(relocationOrder({ status: 'COMPLETED', assigneeId: me }), me)).toEqual([]);
  });

  it('validates the moved vehicles like the service does', () => {
    const order = relocationOrder({ quantity: 2 });
    expect(validMovedVehicles(order, [])).toMatch(/al menos/);
    expect(validMovedVehicles(order, ['veh-1', 'veh-1'])).toMatch(/repetidos/);
    expect(validMovedVehicles(order, ['veh-1', 'veh-2', 'veh-3'])).toMatch(/máximo 2/);
    expect(validMovedVehicles(order, ['veh-1', 'veh-2'])).toBeNull();
  });

  it('an active order past its deadline is overdue, a finished one is not', () => {
    const late = new Date('2026-11-29T12:00:00.000Z');
    expect(isOverdue(relocationOrder(), late)).toBe(true);
    expect(isOverdue(relocationOrder(), new Date('2026-11-29T10:30:00.000Z'))).toBe(false);
    expect(isOverdue(relocationOrder({ status: 'COMPLETED' }), late)).toBe(false);
  });
});

describe('battery level', () => {
  const vehicle = { vehicleId: 'veh-1', vehicleType: 'BIKE' as const, zoneId: 'tafira', odometerKm: 0,
    kmSinceService: 0, ridesSinceService: 0, batteryAlert: 'NORMAL' as const };

  it('classifies against the 15 % threshold of telemetry', () => {
    expect(batteryLevel({ ...vehicle, batteryLevel: null })).toBe('unknown');
    expect(batteryLevel({ ...vehicle, batteryLevel: 14 })).toBe('critical');
    expect(batteryLevel({ ...vehicle, batteryLevel: 15 })).toBe('low');
    expect(batteryLevel({ ...vehicle, batteryLevel: 30 })).toBe('ok');
  });
});
