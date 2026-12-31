/** Vehículos libres: lo que ya se sabe ocupado no vuelve a parecer libre por el retraso de availability, ni se oculta para siempre. */
import { describe, expect, it } from 'vitest';
import { activeReservation, activeRide, NOW, page, USER_ID, vehicle } from '../fixtures';
import { failure, tripWorld } from './tripDoubles';

type World = ReturnType<typeof tripWorld>;

const idsFound = async ({ fleet }: World) => (await fleet.search({})).items.map(({ vehicleId }) => vehicleId);
const listed = ({ vehicles }: World, updatedAt: Date, vehicleId = 'veh-0042') =>
  vehicles.search.mockResolvedValue(page([vehicle({ vehicleId, updatedAt: updatedAt.toISOString() }), vehicle({ vehicleId: 'veh-0050' })]));
const secondsFromNow = (seconds: number) => new Date(NOW.getTime() + seconds * 1000);

describe('available vehicles', () => {
  it('passes on the filters, the cursor and the signal, and keeps the cursor of the answer', async () => {
    const { fleet, vehicles } = tripWorld();
    const { signal } = new AbortController();
    vehicles.search.mockResolvedValue(page([vehicle()], 'next'));

    const found = await fleet.search({ zoneId: 'tafira', vehicleType: 'BIKE', cursor: 'abc' }, { signal });

    expect(vehicles.search).toHaveBeenCalledWith({ zoneId: 'tafira', vehicleType: 'BIKE', cursor: 'abc' }, { signal });
    expect(found).toEqual(page([vehicle()], 'next'));
  });

  it.each([
    ['reserved', (world: World) => world.trips.record({ kind: 'reserved', reservation: activeReservation() })],
    ['in use', (world: World) => world.trips.record({ kind: 'riding', ride: activeRide() })],
  ])('the vehicle that is %s by the person never looks free, however late the list is', async (_state, record) => {
    const world = tripWorld();
    listed(world, secondsFromNow(3600));
    record(world);

    await world.time.advance(3_600_000);

    expect(await idsFound(world)).toEqual(['veh-0050']);
  });

  it('a released vehicle stays hidden while the list is stale and is back as soon as availability knows', async () => {
    const world = tripWorld();
    const reservedAt = secondsFromNow(0);
    world.trips.record({ kind: 'reserved', reservation: activeReservation({ reservedAt: reservedAt.toISOString() }) });
    world.trips.record({ kind: 'none' });

    listed(world, secondsFromNow(-600));
    expect(await idsFound(world)).toEqual(['veh-0050']);
    listed(world, secondsFromNow(5));

    expect(await idsFound(world)).toEqual(['veh-0042', 'veh-0050']);
  });

  it('a finished ride frees its vehicle with the event of the finish, not with the one of the start', async () => {
    const world = tripWorld();
    world.trips.record({ kind: 'riding', ride: activeRide({ startedAt: secondsFromNow(-60).toISOString() }) });
    world.trips.record({ kind: 'none' });

    listed(world, secondsFromNow(-60));
    expect(await idsFound(world)).toEqual(['veh-0050']);
    listed(world, secondsFromNow(-1));

    expect(await idsFound(world)).toEqual(['veh-0042', 'veh-0050']);
  });

  it('a rejected vehicle is forgotten after two minutes even if availability never says anything newer', async () => {
    const world = tripWorld();
    listed(world, secondsFromNow(-600));
    world.rides.start.mockRejectedValue(failure(409, 'vehicle-not-available', { vehicleId: 'veh-0042' }));

    await world.rideWorkflow.start(USER_ID, { vehicleId: 'veh-0042' });

    expect(await idsFound(world)).toEqual(['veh-0050']);
    await world.time.advance(119_999);
    expect(await idsFound(world)).toEqual(['veh-0050']);
    await world.time.advance(1);
    expect(await idsFound(world)).toEqual(['veh-0042', 'veh-0050']);
  });
});
