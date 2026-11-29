/** Casos de uso con puertos falsos: Idempotency-Key reutilizada tras fallos de red, validaciones y orden ya abierta. */
import { describe, expect, it } from 'vitest';
import { ApiError } from '../../src/application/apiError';
import { IdempotentActions } from '../../src/application/idempotentActions';
import { MaintenanceWorkflow } from '../../src/application/maintenanceWorkflow';
import type { FleetAvailability, MaintenanceOrders, RelocationOrders } from '../../src/application/ports';
import { RelocationWorkflow } from '../../src/application/relocationWorkflow';
import { maintenanceOrder, relocationOrder } from '../fixtures';

const ME = 'usr-tecnico-01';

function counter(): () => string {
  let n = 0;
  return () => `key-${++n}`;
}

function fakeMaintenance(results: Array<unknown>) {
  const keys: string[] = [];
  const bodies: Array<object | undefined> = [];
  const orders: MaintenanceOrders = {
    list: async () => ({ items: [] }),
    open: async (_order, key) => next(key, undefined),
    act: async (_id, _action, body, key) => next(key, body),
  };
  async function next(key: string, body: object | undefined) {
    keys.push(key);
    bodies.push(body);
    const result = results.shift();
    if (result instanceof Error) {
      throw result;
    }
    return result as never;
  }
  return { orders, keys, bodies };
}

const networkDown = () => ApiError.network('corr-1', 'timeout');
const conflict = () => new ApiError(409, '/problems/invalid-state-transition', 'Conflict', 'no', 'corr-2');

describe('idempotent actions', () => {
  it('a retry after a network failure reuses the same key', async () => {
    const fake = fakeMaintenance([networkDown(), maintenanceOrder({ status: 'WITHDRAWN' })]);
    const workflow = new MaintenanceWorkflow(fake.orders, new IdempotentActions(counter()), ME);
    const order = maintenanceOrder();

    await expect(workflow.perform(order, 'withdraw')).rejects.toThrow(ApiError);
    await workflow.perform(order, 'withdraw');

    expect(fake.keys).toEqual(['key-1', 'key-1']);
  });

  it('after an answer from the service the next attempt gets a new key', async () => {
    const fake = fakeMaintenance([conflict(), maintenanceOrder({ status: 'WITHDRAWN' }), maintenanceOrder()]);
    const workflow = new MaintenanceWorkflow(fake.orders, new IdempotentActions(counter()), ME);
    const order = maintenanceOrder();

    await expect(workflow.perform(order, 'withdraw')).rejects.toThrow(ApiError);
    await workflow.perform(order, 'withdraw');
    await workflow.perform(order, 'withdraw');

    expect(fake.keys).toEqual(['key-1', 'key-2', 'key-3']);
  });

  it('the same action with different data is a different operation', async () => {
    const fake = fakeMaintenance([networkDown(), maintenanceOrder()]);
    const workflow = new MaintenanceWorkflow(fake.orders, new IdempotentActions(counter()), ME);
    const ready = maintenanceOrder({ status: 'READY_FOR_SERVICE' });

    await expect(workflow.perform(ready, 'return-to-service', { zoneId: 'tafira' })).rejects.toThrow();
    await workflow.perform(ready, 'return-to-service', { zoneId: 'triana' });

    expect(fake.keys).toEqual(['key-1', 'key-2']);
    expect(fake.bodies).toEqual([{ zoneId: 'tafira' }, { zoneId: 'triana' }]);
  });
});

describe('maintenance workflow', () => {
  it('refuses an action the current state does not allow, without calling the service', async () => {
    const fake = fakeMaintenance([]);
    const workflow = new MaintenanceWorkflow(fake.orders, new IdempotentActions(counter()), ME);

    await expect(workflow.perform(maintenanceOrder({ status: 'PENDING' }), 'return-to-service', { zoneId: 'x' }))
      .rejects.toThrow(/no se puede/);
    expect(fake.keys).toEqual([]);
  });

  it('returning needs a zone and cancelling needs a reason', async () => {
    const fake = fakeMaintenance([maintenanceOrder({ status: 'CANCELLED' })]);
    const workflow = new MaintenanceWorkflow(fake.orders, new IdempotentActions(counter()), ME);

    await expect(workflow.perform(maintenanceOrder({ status: 'READY_FOR_SERVICE' }), 'return-to-service')).rejects.toThrow(/zona/);
    await expect(workflow.perform(maintenanceOrder(), 'cancel', { reason: '   ' })).rejects.toThrow(/motivo/);
    await workflow.perform(maintenanceOrder(), 'cancel', { reason: ' Ya estaba cargado ' });

    expect(fake.bodies).toEqual([{ reason: 'Ya estaba cargado' }]);
  });

  it('opening an order for a vehicle that already has one reports the existing order', async () => {
    const existing = new ApiError(409, '/problems/active-order-exists', 'Conflict', 'x', 'c', [], { existingOrderId: 'mnt-0042' });
    const fake = fakeMaintenance([existing]);
    const workflow = new MaintenanceWorkflow(fake.orders, new IdempotentActions(counter()), ME);

    const result = await workflow.open({ vehicleId: 'veh-1', vehicleType: 'BIKE', reason: 'INSPECTION', zoneId: 'tafira' });

    expect(result).toEqual({ kind: 'already-open', orderId: 'mnt-0042' });
  });

  it('"only mine" filters by the technician of the token', async () => {
    let technicianId: string | undefined = 'unset';
    const orders: MaintenanceOrders = {
      list: async (query) => { technicianId = query.technicianId; return { items: [] }; },
      open: async () => { throw new Error('unused'); },
      act: async () => { throw new Error('unused'); },
    };
    const workflow = new MaintenanceWorkflow(orders, new IdempotentActions(counter()), ME);

    await workflow.inbox({ onlyMine: true });
    expect(technicianId).toBe(ME);
    await workflow.inbox({ onlyMine: false });
    expect(technicianId).toBeUndefined();
  });
});

describe('relocation workflow', () => {
  function relocation() {
    const calls: Array<{ action: string; body: object | undefined }> = [];
    const orders: RelocationOrders = {
      list: async () => ({ items: [] }),
      act: async (_id, action, body) => { calls.push({ action, body }); return relocationOrder({ status: 'COMPLETED' }); },
    };
    const availability: FleetAvailability = {
      available: async (zoneId, vehicleType) => ({
        items: [{ vehicleId: 'veh-9', vehicleType, zoneId, status: 'AVAILABLE', reservable: true }],
      }),
    };
    return { calls, workflow: new RelocationWorkflow(orders, availability, new IdempotentActions(counter()), ME) };
  }

  it('completing sends the moved vehicles', async () => {
    const { calls, workflow } = relocation();
    const order = relocationOrder({ status: 'IN_PROGRESS', assigneeId: ME });

    await workflow.perform(order, 'complete', ['veh-1', 'veh-2']);

    expect(calls).toEqual([{ action: 'complete', body: { vehicleIds: ['veh-1', 'veh-2'] } }]);
  });

  it('does not let someone else complete it or move too many vehicles', async () => {
    const { calls, workflow } = relocation();

    await expect(workflow.perform(relocationOrder({ status: 'IN_PROGRESS', assigneeId: 'usr-otro' }), 'complete', ['veh-1']))
      .rejects.toThrow(/no se puede/);
    await expect(workflow.perform(relocationOrder({ status: 'IN_PROGRESS', assigneeId: ME }), 'complete', ['a', 'b', 'c']))
      .rejects.toThrow(/máximo/);
    expect(calls).toEqual([]);
  });

  it('candidates are the available vehicles of the source zone and type', async () => {
    const { workflow } = relocation();

    const candidates = await workflow.candidates(relocationOrder({ sourceZoneId: 'vegueta', vehicleType: 'SCOOTER' }));

    expect(candidates).toEqual([{ vehicleId: 'veh-9', vehicleType: 'SCOOTER', zoneId: 'vegueta', status: 'AVAILABLE', reservable: true }]);
  });
});
