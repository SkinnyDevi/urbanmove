/** Pantallas del viaje y de llegada sobre la app real. */
import { describe, expect, it } from 'vitest';
import { when } from '../../../src/interfaces/ui/labels';
import { hangingReply, headersOf, json, problem, settle } from '../../doubles';
import { activeReservation, activeRide, CORRELATION_ID, finishedRide, page } from '../../fixtures';
import { openApp, press, type App, type Services } from './tripApp';

const ZONE = 'Zona donde dejas el vehículo';
const DISTANCE = 'Distancia en kilómetros (opcional)';
const NOT_A_DISTANCE = 'La distancia debe ser un número de kilómetros mayor o igual que 0';
const DETAIL = '#/historial/viajes/ride-0456';

const riding = { listRides: () => json(200, page([activeRide()])), getRide: () => json(200, activeRide()) };
const reserved = {
  listReservations: () => json(200, page([activeReservation()])),
  getReservation: () => json(200, activeReservation()),
};
const openRide = (services: Partial<Services> = {}) => openApp({ at: '#/viaje', services: { ...riding, ...services } });
const bodies = ({ sent }: App) => sent('finishRide').map(({ init }) => JSON.parse(String(init.body)));

describe('a ride in progress', () => {
  it('shows the vehicle, where it started and a stopwatch that is not announced', async () => {
    const { facts, headings, main, clock, time } = await openRide();
    const timer = main().querySelector('[role="timer"]')!;

    expect(headings()).toEqual(['H1 Mi viaje', 'H2 Patinete veh-0042']);
    expect(timer.getAttribute('aria-label')).toBe('Tiempo de viaje');
    expect(facts()).toEqual({ 'Zona de salida': 'Campus de Tafira (ULPGC)', Empezó: when('2026-12-01T08:40:00.000Z') });
    expect(clock()).toBe('20:00');
    expect([timer.getAttribute('aria-live'), timer.closest('[aria-live], [role="status"]')]).toEqual([null, null]);
    await time.advance(5000);
    expect(clock()).toBe('20:05');
  });

  it('says which field is required and how to write the distance', async () => {
    const { labelled, main } = await openRide();

    expect([labelled(ZONE).required, labelled(DISTANCE).required]).toEqual([true, false]);
    const hint = main().querySelector(`#${labelled(DISTANCE).getAttribute('aria-describedby')}`);
    expect(hint?.textContent).toBe('Aproximada, por ejemplo 6,4.');
  });

  it('shows neither rates nor an estimated cost', async () => {
    const { main } = await openRide();

    expect(main().textContent).toContain('Verás el coste al terminar el viaje.');
    expect(main().textContent).not.toMatch(/€|EUR|\/min/);
  });

  it('the stopwatch works even if the zones fail, and they can be retried', async () => {
    const { clock, labelled, named, services } = await openRide({ listZones: () => problem(404, 'not-found') });
    expect(clock()).toBe('20:00');
    services.listZones = () => json(200, { items: [{ zoneId: 'tafira', name: 'Tafira' }] });

    await press(named('Reintentar'));

    expect(labelled(ZONE)).toBeTruthy();
  });

  it.each([
    ['', { destinationZoneId: 'mesa-y-lopez' }],
    ['6,4', { destinationZoneId: 'mesa-y-lopez', distanceKm: 6.4 }],
    [' 0.5 ', { destinationZoneId: 'mesa-y-lopez', distanceKm: 0.5 }],
  ])('finishes once with the distance «%s» and opens its detail', async (distance, body) => {
    const app = await openRide({ finishRide: () => json(200, finishedRide()) });
    app.labelled(ZONE).value = 'mesa-y-lopez';
    app.labelled(DISTANCE).value = distance;
    const button = app.named('Terminar viaje');

    button.click();
    button.click();
    await settle();

    expect(bodies(app)).toEqual([body]);
    expect(headersOf(app.sent('finishRide')[0])['Idempotency-Key']).toBeTruthy();
    expect(app.address.history).toEqual([DETAIL]);
    expect(app.root.querySelector('nav')?.textContent).not.toContain('Mi viaje');
  });

  it.each([
    ['without a zone', '', '', ZONE, 'Elige la zona donde dejas el vehículo'],
    ['with a negative distance', 'tafira', '-1', DISTANCE, NOT_A_DISTANCE],
    ['with a distance that is not a number', 'tafira', 'mucha', DISTANCE, NOT_A_DISTANCE],
    ['with a hexadecimal distance', 'tafira', '0x10', DISTANCE, NOT_A_DISTANCE],
    ['with a distance with an exponent', 'tafira', '1e200', DISTANCE, NOT_A_DISTANCE],
    ['with a distance with two separators', 'tafira', '1.234,5', DISTANCE, NOT_A_DISTANCE],
    ['with a distance without its whole part', 'tafira', ',5', DISTANCE, NOT_A_DISTANCE],
    ['with a distance with its unit', 'tafira', '6,4 km', DISTANCE, NOT_A_DISTANCE],
  ])('%s sends nothing, says why and takes the focus to the field', async (_name, zoneId, distance, field, reason) => {
    const app = await openRide();
    app.labelled(ZONE).value = zoneId;
    app.labelled(DISTANCE).value = distance;

    await press(app.named('Terminar viaje'));

    expect(bodies(app)).toEqual([]);
    expect(app.labelled(field).getAttribute('aria-invalid')).toBe('true');
    expect(app.main().querySelector(`#${app.labelled(field).id}-error`)?.textContent).toBe(reason);
    expect(document.activeElement).toBe(app.labelled(field));
  });

  it('a zone that the service rejects is explained in its field', async () => {
    const app = await openRide({
      finishRide: () => problem(400, 'validation', { errors: [{ field: 'destinationZoneId', message: 'unknown' }] }),
    });
    app.labelled(ZONE).value = 'tafira';

    await press(app.named('Terminar viaje'));

    expect(app.main().querySelector('#ride-destination-error')?.textContent).toBe('El servicio no ha aceptado este dato. Revísalo.');
    expect(document.activeElement).toBe(app.labelled(ZONE));
  });

  it('one that was already finished leads to its detail and not to an error', async () => {
    const app = await openRide({
      finishRide: () => problem(409, 'invalid-state-transition', { currentState: 'FINISHED', action: 'FINISH' }),
    });
    app.labelled(ZONE).value = 'tafira';

    await press(app.named('Terminar viaje'));

    expect(app.address.read()).toBe(DETAIL);
    expect(app.notices()).toEqual([expect.stringContaining('Viaje terminado.')]);
  });

  it('a lost answer leads to the detail if the ride did finish', async () => {
    const app = await openRide({ finishRide: hangingReply });
    app.labelled(ZONE).value = 'tafira';
    await press(app.named('Terminar viaje'));
    app.services.getRide = () => json(200, finishedRide());

    await app.time.advance(12_000);

    expect(app.address.read()).toBe(DETAIL);
  });

  it('any other failure is shown with its code, and the ride goes on', async () => {
    const app = await openRide({ finishRide: () => problem(403, 'forbidden') });
    app.labelled(ZONE).value = 'tafira';

    await press(app.named('Terminar viaje'));

    expect(app.notices()[0]).toContain(CORRELATION_ID);
    expect(app.address.read()).toBe('#/viaje');
    expect(app.named('Terminar viaje')).toMatchObject({ disabled: false });
  });

  it('leaving stops the stopwatch and cancels the finish', async () => {
    const app = await openRide({ finishRide: hangingReply });
    app.labelled(ZONE).value = 'tafira';
    await press(app.named('Terminar viaje'));

    app.address.goTo('#/historial');
    await settle();

    expect(app.sent('finishRide')[0].init.signal?.aborted).toBe(true);
    expect(app.screenTasks()).toBe(0);
  });
});

describe('without a ride', () => {
  it('says so, with a link to the vehicles', async () => {
    const { main, named, notices } = await openApp({ at: '#/viaje' });

    expect(main().textContent).toContain('No tienes ningún viaje en curso.');
    expect(named('Buscar un vehículo').getAttribute('href')).toBe('#/vehiculos');
    expect(notices()).toEqual([]);
  });

  it('with a reservation, links to it', async () => {
    const { main, named } = await openApp({ at: '#/viaje', services: reserved });

    expect(main().textContent).toContain('No tienes ningún viaje en curso, pero sí una reserva.');
    expect(named('Ir a mi reserva').getAttribute('href')).toBe('#/reserva');
  });
});

describe('the arrival screen', () => {
  const leaveWhileStarting = async (services: Partial<Services>) => {
    const app = await openApp({ services: { ...services, startRide: hangingReply } });
    await press(app.named('Empezar viaje: Bicicleta veh-0050'));
    app.address.goTo('#/');
    await settle();
    expect([app.address.read(), app.notices()]).toEqual(['#/', []]);
    return app;
  };

  it.each([
    ['the ride, even if its reservation is still ACTIVE', { ...reserved, ...riding }, '#/viaje'],
    ['the reservation', reserved, '#/reserva'],
    ['the vehicles when there is nothing', {}, '#/vehiculos'],
  ])('leads to %s, without staying in the history', async (_name, services, link) => {
    const { address } = await openApp({ at: '#/', services });

    expect(address.history).toEqual([link]);
  });

  it.each([
    ['the vehicles', {}, '#/vehiculos'],
    ['the reservation it was asked for with', reserved, '#/reserva'],
  ])('when the ride that was expected does not appear, says so on arriving at %s', async (_name, services, link) => {
    const { address, notices, time } = await leaveWhileStarting(services);

    await time.advance(24_000);

    expect(address.read()).toBe(link);
    expect(notices()).toEqual([expect.stringContaining('No consta que se hiciera lo último que pediste. Puedes volver a intentarlo.')]);
  });

  it('says nothing of the kind when it does appear, nor when nothing was expected', async () => {
    const found = await leaveWhileStarting({});
    Object.assign(found.services, riding);
    // Antes de que se cierre solo el aviso que pudiera haber.
    await found.time.advance(3000);
    expect([found.address.read(), found.notices()]).toEqual(['#/viaje', []]);

    const usual = await openApp({ at: '#/' });
    expect([usual.address.read(), usual.notices()]).toEqual(['#/vehiculos', []]);
  });

  it('says what it is checking', async () => {
    const { headings, main } = await openApp({ at: '#/', services: { listRides: hangingReply } });

    expect(headings()).toEqual(['H1 Tu trayecto']);
    expect(main().textContent).toContain('Antes de seguir, comprobamos si tienes un viaje o una reserva en curso.');
  });

  it('if it cannot be checked, does not suppose that there is nothing', async () => {
    const { address, main, named, services } = await openApp({ at: '#/', services: { listRides: () => problem(400, 'validation') } });
    expect(address.read()).toBe('#/');
    expect(main().textContent).toContain(CORRELATION_ID);
    services.listRides = riding.listRides;
    services.getRide = riding.getRide;

    await press(named('Reintentar'));

    expect(address.read()).toBe('#/viaje');
  });

  it('leaving it cancels the search', async () => {
    const { address, sent } = await openApp({ at: '#/', services: { listRides: hangingReply } });

    address.goTo('#/historial');
    await settle();

    expect(sent('listRides').at(-1)?.init.signal?.aborted).toBe(true);
    expect(address.read()).toBe('#/historial');
  });
});
