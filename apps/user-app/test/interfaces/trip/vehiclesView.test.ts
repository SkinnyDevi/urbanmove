/** Pantalla de vehículos sobre la app real: lista, filtros y acciones de cada tarjeta. */
import { describe, expect, it } from 'vitest';
import { hangingReply, headersOf, json, problem, settle } from '../../doubles';
import { activeReservation, activeRide, CORRELATION_ID, page, vehicle } from '../../fixtures';
import { choose, openApp, press, type App } from './tripApp';

const RESERVE = 'Reservar: Patinete veh-0042';
const START = 'Empezar viaje: Patinete veh-0042';

const cards = ({ main }: App) => [...main().querySelectorAll('li.card h2')].map((name) => name.textContent);

describe('the list of vehicles', () => {
  it('shows each vehicle with its zone, its low battery and everything that can be done with it', async () => {
    const { headings, main, named } = await openApp({
      services: { listVehicleAvailability: () => json(200, page([vehicle({ batteryLow: true }), vehicle({ vehicleId: 'veh-0050' })])) },
    });
    const [low, other] = main().querySelectorAll('li.card');

    expect(headings()).toEqual(['H1 Vehículos', 'H2 Patinete veh-0042', 'H2 Patinete veh-0050']);
    expect(low.textContent).toContain('Campus de Tafira (ULPGC)');
    expect(low.querySelector('.badge-warn')?.textContent).toBe('Batería baja');
    expect(other.querySelector('.badge-warn')).toBeNull();
    expect([...low.querySelectorAll('button')].map((button) => button.getAttribute('aria-label'))).toEqual([RESERVE, START]);
    expect(named('Informar de una incidencia: Patinete veh-0042').getAttribute('href')).toBe('#/incidencias/nueva?vehiculo=veh-0042');
  });

  it('filters by zone and type with labelled controls, and cancels the list it replaces', async () => {
    const { labelled, sent, services } = await openApp();
    services.listVehicleAvailability = hangingReply;

    choose(labelled('Zona'), 'mesa-y-lopez');
    await settle();
    choose(labelled('Tipo'), 'BIKE');
    await settle();

    const [, byZone, byBoth] = sent('listVehicleAvailability');
    expect(byZone.url).toContain('?zoneId=mesa-y-lopez&status=AVAILABLE');
    expect(byBoth.url).toContain('?zoneId=mesa-y-lopez&vehicleType=BIKE&status=AVAILABLE');
    expect([byZone.init.signal?.aborted, byBoth.init.signal?.aborted]).toEqual([true, false]);
  });

  it('announces how many there are after a filter, but not on arrival', async () => {
    const app = await openApp();
    const announced = () => app.main().querySelector('.load-status')?.textContent;
    expect(announced()).toBe('');

    choose(app.labelled('Tipo'), 'BIKE');
    await settle();

    expect(announced()).toBe('2 resultados.');
  });

  it('loads more pages with the same filters', async () => {
    const app = await openApp({ services: { listVehicleAvailability: () => json(200, page([vehicle()], 'next')) } });
    app.services.listVehicleAvailability = () => json(200, page([vehicle({ vehicleId: 'veh-0051' })]));

    await press(app.named('Cargar más vehículos'));

    expect(app.sent('listVehicleAvailability')[1].url).toContain('cursor=next');
    expect(cards(app)).toEqual(['Patinete veh-0042', 'Patinete veh-0051']);
  });

  it('the filters are a named group, and the zones are offered only once', async () => {
    const { labelled, main } = await openApp();
    expect(main().querySelector('[role="group"]')?.getAttribute('aria-label')).toBe('Filtros');

    choose(labelled('Tipo'), 'BIKE');
    await settle();

    const offered = [...labelled('Zona').querySelectorAll('option')].map((option) => option.textContent);
    expect(offered).toEqual(['Todas', 'Campus de Tafira (ULPGC)', 'Mesa y López']);
  });

  it('says so when there is none', async () => {
    const { main } = await openApp({ services: { listVehicleAvailability: () => json(200, page([])) } });

    expect(main().textContent).toContain('Ahora mismo no hay vehículos libres con estos filtros.');
  });

  it('shows the error with its code and lets the person retry', async () => {
    const app = await openApp({ services: { listVehicleAvailability: () => problem(400, 'validation') } });
    expect(app.main().textContent).toContain(`Código para soporte: ${CORRELATION_ID}`);
    app.services.listVehicleAvailability = () => json(200, page([vehicle()]));

    await press(app.named('Reintentar: lista de vehículos'));

    expect(cards(app)).toEqual(['Patinete veh-0042']);
  });

  it('works without the names of the zones, and asks for them again with the next list', async () => {
    const app = await openApp({ services: { listZones: () => problem(404, 'not-found') } });
    expect(app.main().querySelector('li.card dd')?.textContent).toBe('tafira');
    const notice = [...app.main().querySelectorAll('[role="status"]')].map((region) => region.textContent);
    expect(notice).toContain('No se han podido cargar los nombres de las zonas.');
    app.services.listZones = () => json(200, { items: [{ ...vehicle(), zoneId: 'tafira', name: 'Tafira' }] });

    choose(app.labelled('Tipo'), 'SCOOTER');
    await settle();

    expect(app.main().querySelector('li.card dd')?.textContent).toBe('Tafira');
    expect(app.main().textContent).not.toContain('No se han podido cargar los nombres');
    expect([...app.labelled('Zona').querySelectorAll('option')].map((option) => option.textContent)).toEqual(['Todas', 'Tafira']);
  });

  it('does not wait for the zones to show the vehicles', async () => {
    const app = await openApp({ services: { listZones: hangingReply } });

    expect(cards(app)).toHaveLength(2);
  });

  it.each([
    ['riding', { listRides: () => json(200, page([activeRide()])), getRide: () => json(200, activeRide()) }, 'Ir a mi viaje', '#/viaje'],
    [
      'reserved',
      { listReservations: () => json(200, page([activeReservation()])), getReservation: () => json(200, activeReservation()) },
      'Ir a mi reserva',
      '#/reserva',
    ],
  ])('reminds who is %s of it, with a link', async (kind, services, name, link) => {
    const { main, named } = await openApp({ services });

    expect(main().textContent).toContain(kind === 'riding' ? 'Tienes un viaje en curso.' : 'Tienes una reserva activa.');
    expect(named(name).getAttribute('href')).toBe(link);
  });
});

describe('a trip that is found when the list is already there', () => {
  const found = { getReservation: () => json(200, activeReservation()) };
  const reservedLater = async (items = [vehicle(), vehicle({ vehicleId: 'veh-0050' })]) => {
    let answer: (response: Response) => void = () => undefined;
    const app = await openApp({
      services: {
        ...found,
        listVehicleAvailability: () => json(200, page(items)),
        listReservations: () => new Promise<Response>((resolve) => (answer = resolve)),
      },
    });
    const isFound = async () => {
      app.services.listReservations = () => json(200, page([activeReservation()]));
      answer(json(200, page([activeReservation()])));
      await settle();
    };
    return { app, isFound };
  };

  it('its vehicle is no longer offered, and who was on it is told so and does not lose the focus', async () => {
    const { app, isFound } = await reservedLater();
    expect(cards(app)).toEqual(['Patinete veh-0042', 'Patinete veh-0050']);
    app.named(RESERVE).focus();

    await isFound();

    expect(cards(app)).toEqual(['Patinete veh-0050']);
    expect(document.activeElement).toBe(app.main().querySelector('section[aria-label="Vehículos disponibles"]'));
    expect(app.status()).toBe('Ese vehículo ya es el de tu trayecto: lo hemos quitado de la lista.');
    expect(app.sent('listVehicleAvailability')).toHaveLength(1);
  });

  it('the focus stays where it was if it was somewhere else', async () => {
    const { app, isFound } = await reservedLater();
    app.labelled('Zona').focus();

    await isFound();

    expect(document.activeElement).toBe(app.labelled('Zona'));
    expect(app.status()).toBe('');
  });

  it('if it was the only one, asks again and says that there is none', async () => {
    const { app, isFound } = await reservedLater([vehicle()]);

    await isFound();

    expect(app.main().textContent).toContain('Ahora mismo no hay vehículos libres con estos filtros.');
  });
});

describe('reserving from the list', () => {
  it('a double click reserves once, with an idempotency key, and opens the reservation', async () => {
    const { named, notices, sent, address, root, services } = await openApp();
    services.createReservation = () => json(201, activeReservation());
    services.getReservation = () => json(200, activeReservation());
    const button = named(RESERVE);

    button.click();
    button.click();
    await settle();

    const [call, ...others] = sent('createReservation');
    expect(others).toEqual([]);
    expect(JSON.parse(String(call.init.body))).toEqual({ vehicleId: 'veh-0042' });
    expect(headersOf(call)['Idempotency-Key']).toBeTruthy();
    expect(address.read()).toBe('#/reserva');
    // Es el vehículo que ha pedido: no hay nada que explicar.
    expect(notices()).toEqual([]);
    expect(root.querySelector('nav')?.textContent).toContain('Mi reserva');
  });

  it('the whole screen is blocked and says what it is doing until there is an answer', async () => {
    const { labelled, main, named, sent, status, services } = await openApp();
    const progress = main().querySelector('.trip-status');
    services.createReservation = hangingReply;

    await press(named(RESERVE));
    await press(named('Empezar viaje: Bicicleta veh-0050'));

    expect(status()).toBe('Reservando…');
    expect(named('Reservar: Bicicleta veh-0050')).toMatchObject({ disabled: true });
    expect(labelled('Zona')).toMatchObject({ disabled: true });
    // Zona viva que ya estaba en la página y fuera de lo que está ocupado: si no, no se anunciaría.
    expect(main().querySelector('.trip-status')).toBe(progress);
    expect([progress?.getAttribute('role'), progress?.closest('[aria-busy="true"]')]).toEqual(['status', null]);
    expect(sent('startRide')).toEqual([]);
  });

  it('opens the reservation that already existed and explains it', async () => {
    const other = activeReservation({ reservationId: 'res-9', vehicleId: 'veh-0009' });
    const { named, main, notices, address, services } = await openApp();
    services.createReservation = () => problem(409, 'active-reservation-exists', { existingReservationId: 'res-9' });
    services.getReservation = () => json(200, other);

    await press(named(RESERVE));

    expect(address.read()).toBe('#/reserva');
    expect(main().textContent).toContain('Patinete veh-0009');
    expect(notices()[0]).toContain('Ya tenías una reserva activa de otro vehículo.');
  });

  it('says why it has not reserved if the service still has open the reservation of a ride just finished', async () => {
    const used = activeReservation({ reservationId: 'res-9', vehicleId: 'veh-0009' });
    const { core, named, notices, address, services, time } = await openApp();
    core.activeTrip.record({ kind: 'riding', ride: activeRide({ vehicleId: 'veh-0009', reservationId: 'res-9' }) });
    core.activeTrip.record({ kind: 'none' });
    services.createReservation = () => problem(409, 'active-reservation-exists', { existingReservationId: 'res-9' });
    services.getReservation = () => json(200, used);

    await press(named(RESERVE));
    await time.advance(3500);

    expect(address.read()).toBe('#/vehiculos');
    expect(notices()).toEqual([expect.stringContaining('espera unos segundos y vuelve a intentarlo')]);
  });

  it('a vehicle that is no longer available goes away with a notice, and does not come back with the filters', async () => {
    const app = await openApp();
    app.services.createReservation = () => problem(409, 'vehicle-not-available', { vehicleId: 'veh-0042', currentState: 'RESERVED' });
    const { named, sent, notices, main } = app;
    named(RESERVE).focus();

    await press(named(RESERVE));

    expect(notices()[0]).toContain('Ese vehículo ya no está disponible. Elige otro.');
    expect(sent('listVehicleAvailability')).toHaveLength(2);
    expect(cards(app)).toEqual(['Bicicleta veh-0050']);
    expect(document.activeElement).toBe(main().querySelector('section[aria-label="Vehículos disponibles"]'));
    choose(app.labelled('Tipo'), 'SCOOTER');
    await settle();
    expect(cards(app)).toEqual(['Bicicleta veh-0050']);
  });

  it('any other error is shown with its code and the list stays as it was', async () => {
    const app = await openApp();
    app.services.createReservation = () => problem(404, 'not-found');

    await press(app.named(RESERVE));

    expect(app.notices()[0]).toContain(CORRELATION_ID);
    expect(app.status()).toBe('');
    expect(app.sent('listVehicleAvailability')).toHaveLength(1);
    expect(app.named(RESERVE)).toMatchObject({ disabled: false });
    app.services.createReservation = hangingReply;
    await press(app.named(RESERVE));
    expect(app.notices()).toEqual([]);
  });
});

describe('starting a ride from the list', () => {
  it('starts it without a reservation and opens it', async () => {
    const { named, sent, address, root, services } = await openApp();
    services.startRide = () => json(201, activeRide({ reservationId: null }));
    services.getRide = () => json(200, activeRide({ reservationId: null }));

    await press(named(START));

    expect(JSON.parse(String(sent('startRide')[0].init.body))).toEqual({ vehicleId: 'veh-0042' });
    expect(address.read()).toBe('#/viaje');
    expect(root.querySelector('nav')?.textContent).toContain('Mi viaje');
  });

  it('a ride that starts after the client has given up is found and shown', async () => {
    const { named, status, address, services, time } = await openApp();
    const createdAt = time.now().getTime() + 14_000;
    services.startRide = hangingReply;
    services.listRides = () => json(200, page(time.now().getTime() >= createdAt ? [activeRide()] : []));
    services.getRide = () => json(200, activeRide());

    await press(named(START));
    await time.advance(11_000);
    expect(status()).toBe('El servicio está tardando en responder. Estamos comprobando si se ha hecho: no hace falta que lo repitas.');
    await time.advance(6000);

    expect(address.read()).toBe('#/viaje');
  });

  it('a refusal after a lost attempt is checked even if the clock is corrected backwards meanwhile', async () => {
    // La respuesta al segundo intento, que llega casi al final de su segundo, retrasa la hora estimada: parece que no ha habido corte.
    const { named, sent, address, services, time } = await openApp({ reloadedAt: new Date('2026-12-01T09:00:00.050Z') });
    await time.advance(5700);
    const listedAt = time.now().getTime() + 5000;
    services.startRide = (call) => (sent('startRide').length === 1 ? hangingReply(call) : problem(409, 'vehicle-not-available'));
    services.listRides = () => json(200, page(time.now().getTime() >= listedAt ? [activeRide()] : []));
    services.getRide = () => json(200, activeRide());

    await press(named(START));
    await time.advance(9000);

    expect(sent('startRide')).toHaveLength(2);
    expect(address.read()).toBe('#/viaje');
  });

  it('if it cannot even be checked, goes to the arrival screen, which insists, without inviting to repeat it', async () => {
    const { named, main, notices, address, services } = await openApp();
    services.startRide = () => problem(409, 'concurrent-update');
    services.listRides = () => problem(400, 'validation');

    await press(named(START));

    expect(address.read()).toBe('#/');
    expect(notices()).toEqual([]);
    expect(main().textContent).toContain('Puede que lo que acabas de pedir se haya hecho');
    expect(named('Reintentar')).toBeTruthy();
    services.listRides = () => json(200, page([activeRide()]));
    services.getRide = () => json(200, activeRide());
    await press(named('Reintentar'));

    expect(address.read()).toBe('#/viaje');
    expect(main().querySelector('h1')?.textContent).toBe('Mi viaje');
  });

  it('leaving halfway cancels everything and goes first through the arrival screen, which finds the ride', async () => {
    const { named, sent, address, services, time } = await openApp();
    services.startRide = hangingReply;
    await press(named(START));
    services.listRides = () => json(200, page([activeRide()]));
    services.getRide = () => json(200, activeRide());

    address.goTo('#/perfil');
    await settle();

    expect(sent('startRide')[0].init.signal?.aborted).toBe(true);
    expect(address.read()).toBe('#/viaje');
    await time.advance(3000);
    expect(sent('startRide')).toHaveLength(1);
  });
});

it('leaving the list stops following the trip', async () => {
  const { address, core, main } = await openApp();
  const banner = main().querySelector('.trip-banner');
  address.goTo('#/historial');
  await settle();

  core.activeTrip.record({ kind: 'riding', ride: activeRide() });

  expect(banner?.textContent).toBe('');
});

it('leaving the list cancels its requests and leaves no timer', async () => {
  const { address, sent, screenTasks } = await openApp({
    services: { listVehicleAvailability: hangingReply, listRides: hangingReply },
  });

  address.goTo('#/historial');
  await settle();

  expect(sent('listVehicleAvailability')[0].init.signal?.aborted).toBe(true);
  // La de la navegación, que es del marco, sigue: es una petición con su propio límite de tiempo.
  expect(sent('listRides').map(({ init }) => init.signal?.aborted)).toEqual([false, true]);
  expect(screenTasks()).toBe(1);
});
