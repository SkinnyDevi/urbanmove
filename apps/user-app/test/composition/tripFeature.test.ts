/** La feature entera dentro de la app: el recorrido completo, qué pide a los servicios y quién pasa antes por la de inicio. */
import { describe, expect, it } from 'vitest';
import { hangingReply, json, settle } from '../doubles';
import { activeReservation, activeRide, convertedReservation, finishedRide, jwt, page } from '../fixtures';
import { openApp, operationOf, press } from '../interfaces/trip/tripApp';

const START = 'Empezar viaje: Patinete veh-0042';

describe('trip feature', () => {
  it('takes a person from the arrival to the detail of the finished ride, with lists that are always behind', async () => {
    const { address, calls, labelled, named, root, services, time } = await openApp({ at: '#/' });
    expect(address.read()).toBe('#/vehiculos');

    services.createReservation = () => json(201, activeReservation());
    services.getReservation = () => json(200, activeReservation());
    await press(named('Reservar: Patinete veh-0042'));
    expect(address.read()).toBe('#/reserva');

    services.startRide = () => json(201, activeRide());
    services.getRide = () => json(200, activeRide());
    await press(named('Empezar viaje'));
    expect(address.read()).toBe('#/viaje');

    services.finishRide = () => json(200, finishedRide());
    services.getRide = () => json(200, finishedRide());
    services.getReservation = () => json(200, convertedReservation());
    labelled('Zona donde dejas el vehículo').value = 'mesa-y-lopez';
    await press(named('Terminar viaje'));
    expect(address.read()).toBe('#/historial/viajes/ride-0456');

    address.goTo('#/vehiculos');
    await settle();
    expect(root.textContent).not.toContain('Patinete veh-0042');
    expect(named('Reservar: Bicicleta veh-0050')).toBeTruthy();
    expect(calls.filter(({ init }) => init.method === 'POST').map(operationOf)).toEqual([
      'createReservation',
      'startRide',
      'finishRide',
    ]);
    await time.advance(5000);
  });

  it('asks availability only for the list of vehicles, never for the summary, which the user role cannot read', async () => {
    const { address, calls } = await openApp({ at: '#/' });
    for (const link of ['#/reserva', '#/viaje', '#/vehiculos']) {
      address.goTo(link);
      await settle();
    }

    const paths = calls.map(({ url }) => url.split('?')[0]).filter((path) => path.startsWith('/api/availability'));

    expect(new Set(paths)).toEqual(new Set(['/api/availability/availability/vehicles']));
  });

  it('every list is asked for the person, so an administrator does not see the trips of others', async () => {
    const { sent } = await openApp({ at: '#/' });

    const urls = [...sent('listRides'), ...sent('listReservations')].map(({ url }) => url);

    expect(urls.length).toBeGreaterThan(1);
    expect(urls.filter((url) => !url.includes('userId=usr-0007'))).toEqual([]);
  });

  it.each([
    ['reserving', 'Reservar: Patinete veh-0042', 'createReservation'],
    ['starting a ride', START, 'startRide'],
  ] as const)('after leaving halfway through %s, the screens that depend on it wait until it can no longer appear', async (_name, button, operation) => {
    const { address, main, named, services, time } = await openApp();
    services[operation] = hangingReply;
    await press(named(button));
    address.goTo('#/historial');
    await settle();

    for (const link of ['#/vehiculos', '#/reserva', '#/viaje', '#/perfil']) {
      address.goTo(link);
      await settle();
      expect(address.read()).toBe('#/');
    }
    expect(main().textContent).toContain('Puede que lo que acabas de pedir se haya hecho');
    expect(main().textContent).toContain('puede tardar hasta un minuto');
    expect(named('Ver mi historial mientras tanto').getAttribute('href')).toBe('#/historial');
    await time.advance(24_000);
    expect(address.read()).toBe('#/vehiculos');
    address.goTo('#/perfil');
    await settle();

    expect(address.read()).toBe('#/perfil');
  });

  it.each(['#/historial', '#/historial/viajes/ride-1', '#/incidencias', '#/incidencias/nueva?vehiculo=veh-0042', '#/incidencias/inc-1'])(
    'after leaving halfway, %s opens at once, because it does not depend on the trip',
    async (link) => {
      const { address, named, services } = await openApp();
      services.createReservation = hangingReply;
      await press(named('Reservar: Patinete veh-0042'));

      address.goTo(link);
      await settle();

      expect(address.read()).toBe(link);
    },
  );

  it('a ride that starts after reloading the page halfway is found by the new app, but not for another person', async () => {
    const before = await openApp();
    before.services.startRide = hangingReply;
    await press(before.named(START));
    const reloadedAt = new Date(before.time.now().getTime() + 1000);
    const createdAt = reloadedAt.getTime() + 8000;

    const { address, services, time } = await openApp({ reloadedAt });
    services.listRides = () => json(200, page(time.now().getTime() >= createdAt ? [activeRide()] : []));
    services.getRide = () => json(200, activeRide());
    expect(address.read()).toBe('#/');
    await time.advance(12_000);
    expect(address.read()).toBe('#/viaje');

    const saved = JSON.stringify({ userId: 'usr-0008', goal: 'riding', until: createdAt });
    sessionStorage.setItem('urbanmove.user.pendingTrip', saved);
    expect((await openApp({ reloadedAt })).address.read()).toBe('#/vehiculos');
  });

  it('what a person left pending does not hold up the next one', async () => {
    const { address, core, named, services } = await openApp();
    services.startRide = hangingReply;
    await press(named(START));

    core.session.close('logout');
    core.session.open(jwt({ sub: 'usr-0008' }));
    await settle();
    address.goTo('#/perfil');
    await settle();

    expect(address.read()).toBe('#/perfil');
  });

  it('a search of a previous screen does not hide what was just reserved', async () => {
    const { core, named, services } = await openApp();
    services.createReservation = () => json(201, activeReservation());
    services.getReservation = () => json(200, activeReservation());
    services.listReservations = () => json(200, page([]));

    await press(named('Reservar: Patinete veh-0042'));

    expect(core.activeTrip.known()).toEqual({ kind: 'reserved', reservation: activeReservation() });
  });
});
