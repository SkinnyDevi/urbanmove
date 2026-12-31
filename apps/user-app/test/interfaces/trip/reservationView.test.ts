/** Pantalla de la reserva sobre la app real: cuenta atrás, empezar, cancelar y cómo termina. */
import { afterEach, describe, expect, it, vi } from 'vitest';
import { when } from '../../../src/interfaces/ui/labels';
import { hangingReply, headersOf, json, problem, settle } from '../../doubles';
import {
  activeReservation,
  activeRide,
  cancelledReservation,
  convertedReservation,
  expiredReservation,
  finishedRide,
  page,
} from '../../fixtures';
import { openApp, press, pressLosingFocus, type Services } from './tripApp';

const REASON = 'Motivo de la cancelación (opcional)';
const TEN_MINUTES = 600_000;
/** Hecha en otro dispositivo. */
const OTHER = activeReservation({ reservationId: 'res-9', vehicleId: 'veh-0009', expiresAt: '2026-12-01T09:20:00.000Z' });

const openReservation = (services: Partial<Services> = {}) =>
  openApp({
    at: '#/reserva',
    services: {
      listReservations: () => json(200, page([activeReservation()])),
      getReservation: () => json(200, activeReservation()),
      ...services,
    },
  });

describe('an active reservation', () => {
  it('shows the vehicle, the zone by its name and the time left by the clock of the server', async () => {
    const { facts, headings, clock, time } = await openReservation();

    expect(headings()).toEqual(['H1 Mi reserva', 'H2 Patinete veh-0042']);
    expect(clock()).toBe('10:00');
    expect(facts()).toEqual({ Zona: 'Campus de Tafira (ULPGC)', Caduca: when('2026-12-01T09:10:00.000Z') });
    await time.advance(61_000);
    expect(clock()).toBe('08:59');
  });

  it('the countdown is not announced every second, only when little is left', async () => {
    const { main, status, time } = await openReservation();
    const timer = main().querySelector('[role="timer"]')!;

    expect([timer.getAttribute('aria-live'), timer.closest('[aria-live], [role="status"]')]).toEqual([null, null]);
    expect(timer.getAttribute('aria-label')).toBe('Tiempo restante');
    expect(timer.previousElementSibling?.getAttribute('aria-hidden')).toBe('true');
    expect(main().querySelector('.trip-status')?.getAttribute('role')).toBe('status');
    expect(status()).toBe('');
    await time.advance(TEN_MINUTES - 300_000);
    expect(status()).toBe('Quedan 5 minutos de reserva.');
    await time.advance(240_000);
    expect(status()).toBe('Queda 1 minuto de reserva.');
  });

  it('opened with little time left, does not claim that there is more', async () => {
    const { status } = await openReservation({
      getReservation: () => json(200, activeReservation({ expiresAt: '2026-12-01T09:03:00.000Z' })),
    });

    expect(status()).toBe('');
  });

  it('opened when the time is already up says so once it is on the page, so that it is announced', async () => {
    const { status, time } = await openReservation({
      getReservation: () => json(200, activeReservation({ expiresAt: '2026-12-01T08:59:00.000Z' })),
    });
    expect(status()).toBe('');

    await time.advance(1000);

    expect(status()).toBe('Se ha agotado el tiempo. Estamos comprobando la reserva…');
  });

  it('a notice is written only once, so that it is not announced every second', async () => {
    const { main, time } = await openReservation();
    await time.advance(TEN_MINUTES - 300_000);
    const written = main().querySelector('.trip-status')?.firstChild;

    await time.advance(5000);

    expect(main().querySelector('.trip-status')?.firstChild).toBe(written);
  });

  it('if the clock turns out to be ahead and there is time left, takes back that it was up', async () => {
    const { clock, device, status, time } = await openReservation();
    device.aheadMs = TEN_MINUTES;
    await time.advance(1000);
    expect(status()).toContain('Se ha agotado el tiempo');

    // Con la primera respuesta se corrige la hora.
    await time.advance(39_000);

    expect([clock(), status()]).toEqual(['09:20', '']);
  });

  it('reaching zero does not expire it: the service is asked until it says so', async () => {
    const { main, clock, status, sent, services, time, root } = await openReservation();
    const askedBefore = sent('getReservation').length;
    await time.advance(TEN_MINUTES - 1);
    expect(sent('getReservation')).toHaveLength(askedBefore);

    await time.advance(1);
    expect(sent('getReservation')).toHaveLength(askedBefore + 1);
    expect([clock(), status()]).toEqual(['00:00', 'Se ha agotado el tiempo. Estamos comprobando la reserva…']);
    expect(main().textContent).not.toContain('ha caducado');
    services.getReservation = () => json(200, expiredReservation());
    await time.advance(1000);

    expect(status()).toBe('La reserva ha caducado y el vehículo vuelve a estar libre.');
    expect(clock()).toBeUndefined();
    expect(main().querySelector('a[href="#/vehiculos"]')).not.toBeNull();
    expect(root.querySelector('nav')?.textContent).not.toContain('Mi reserva');
  });

  it('cancelled by the system says so without its technical reason, and keeps the focus on the screen', async () => {
    const { main, named, status, services, time } = await openReservation();
    services.getReservation = () => json(200, cancelledReservation({ cancellationReason: 'SYSTEM_COMPENSATION: ride-9 took it' }));
    named('Empezar viaje').focus();

    await time.advance(TEN_MINUTES);

    expect(status()).toBe(
      'El sistema ha cancelado la reserva: el vehículo ha dejado de estar disponible o has empezado un viaje con otro.',
    );
    expect(main().textContent).not.toContain('SYSTEM_COMPENSATION');
    expect(document.activeElement).toBe(main().querySelector('.trip-panel'));
  });

  it('closing does not take the focus from the navigation', async () => {
    const { root, services, status, time } = await openReservation();
    const link = root.querySelector<HTMLElement>('nav a')!;
    link.focus();
    services.getReservation = () => json(200, expiredReservation());

    await time.advance(TEN_MINUTES);

    expect(status()).toContain('ha caducado');
    expect(document.activeElement).toBe(link);
  });

  it('converted into a ride leads to it', async () => {
    const { address, services, time } = await openReservation();
    services.getReservation = () => json(200, convertedReservation());
    services.getRide = () => json(200, activeRide());

    await time.advance(TEN_MINUTES);

    expect(address.read()).toBe('#/viaje');
  });

  it('converted into a ride already finished leads to its detail', async () => {
    const { address, services, time } = await openReservation();
    services.getReservation = () => json(200, convertedReservation());
    services.getRide = () => json(200, finishedRide());

    await time.advance(TEN_MINUTES);

    expect(address.read()).toBe('#/historial/viajes/ride-0456');
  });

  it('replaced by another one made elsewhere, shows that one, says so and takes the focus to it', async () => {
    const { headings, labelled, main, named, clock, sent, services, status, time } = await openReservation();
    services.listReservations = () => json(200, page([OTHER]));
    services.getReservation = ({ url }) => json(200, url.endsWith('/res-9') ? OTHER : expiredReservation());
    labelled(REASON).value = 'x'.repeat(281);
    await press(named('Cancelar reserva'));

    await time.advance(TEN_MINUTES);

    expect(headings()).toEqual(['H1 Mi reserva', 'H2 Patinete veh-0009']);
    expect(clock()).toBe('10:00');
    expect(status()).toBe('La reserva anterior ya no estaba activa. Esta es otra que tienes en marcha.');
    expect(document.activeElement).toBe(main().querySelector('.trip-panel'));
    expect([labelled(REASON).value, labelled(REASON).getAttribute('aria-invalid')]).toEqual(['', 'false']);
    services.getReservation = () => json(200, expiredReservation({ reservationId: 'res-9' }));
    services.listReservations = () => json(200, page([]));
    await time.advance(TEN_MINUTES);
    expect(sent('getReservation').at(-1)?.url).toContain('/res-9');
    expect(status()).toContain('ha caducado');
  });

  it('if it cannot be checked, says so and lets the person try again', async () => {
    const { named, notices, status, services, time } = await openReservation();
    services.getReservation = () => problem(403, 'forbidden');
    await time.advance(TEN_MINUTES);
    expect(notices()[0]).toContain('No tienes permiso para hacer esto.');
    expect(status()).toBe('No se ha podido comprobar la reserva.');
    services.getReservation = () => json(200, expiredReservation());

    await press(named('Volver a comprobar'));

    expect(status()).toContain('ha caducado');
    expect(named('Volver a comprobar')).toBeUndefined();
  });

  it('trying again with no time left does not say that it is still active, but that the time is up', async () => {
    const { main, named, status, services, time } = await openReservation();
    services.getReservation = () => problem(403, 'forbidden');
    await time.advance(TEN_MINUTES);
    services.getReservation = () => json(200, activeReservation());

    // Sin foco en el botón, como al pulsarlo con el ratón en Safari.
    await press(named('Volver a comprobar'));

    expect(status()).toBe('Se ha agotado el tiempo. Estamos comprobando la reserva…');
    expect(document.activeElement).toBe(main().querySelector('.trip-panel'));
  });

  it('trying again says so and keeps the focus on the screen, although its button goes away', async () => {
    const { main, named, status, services, time } = await openReservation();
    services.getReservation = () => problem(403, 'forbidden');
    await time.advance(TEN_MINUTES);
    services.getReservation = hangingReply;
    const [button, panel] = [named('Volver a comprobar'), main().querySelector('.trip-panel')!];
    expect(button.compareDocumentPosition(panel)).toBe(Node.DOCUMENT_POSITION_FOLLOWING);
    button.focus();

    await press(named('Volver a comprobar'));

    expect(status()).toBe('Comprobando la reserva…');
    expect(named('Volver a comprobar')).toBeUndefined();
    expect(document.activeElement).toBe(main().querySelector('.trip-panel'));
  });
});

describe('coming back to the tab', () => {
  const visibility = (state: DocumentVisibilityState) => {
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue(state);
    document.dispatchEvent(new Event('visibilitychange'));
  };
  afterEach(() => vi.restoreAllMocks());

  it('after a while asks for the reservation again', async () => {
    const { status, services, time } = await openReservation();
    services.getReservation = () => json(200, cancelledReservation());

    visibility('hidden');
    await time.advance(30_000);
    visibility('visible');
    await settle();

    expect(status()).toBe('La reserva está cancelada.');
  });

  it.each([
    ['while it was being checked', () => problem(503, 'dependency-unavailable'), 'Comprobando la reserva…'],
    ['after failing to check it', () => problem(403, 'forbidden'), 'No se ha podido comprobar la reserva.'],
  ])('%s, checks it again and says how it is', async (_name, failedCheck, before) => {
    const { named, status, services, time } = await openReservation({ cancelReservation: () => problem(403, 'forbidden') });
    services.getReservation = failedCheck;
    await press(named('Cancelar reserva'));
    expect(status()).toBe(before);
    visibility('hidden');
    await time.advance(31_000);
    services.getReservation = () => json(200, activeReservation());

    visibility('visible');
    await settle();

    expect(status()).toBe('La reserva sigue activa.');
    expect(named('Volver a comprobar')).toBeUndefined();
  });

  it('if the focus was on the button to try again, which goes away, takes it to the reservation', async () => {
    const { main, named, services, time } = await openReservation();
    services.getReservation = () => problem(403, 'forbidden');
    await time.advance(TEN_MINUTES);
    named('Volver a comprobar').focus();
    visibility('hidden');
    await time.advance(31_000);
    services.getReservation = hangingReply;

    visibility('visible');
    await settle();

    expect(named('Volver a comprobar')).toBeUndefined();
    expect(document.activeElement).toBe(main().querySelector('.trip-panel'));
  });

  it('coming back does not take the focus from where it was', async () => {
    const { labelled, time } = await openReservation();
    labelled(REASON).focus();
    visibility('hidden');
    await time.advance(31_000);

    visibility('visible');
    await settle();

    expect(document.activeElement).toBe(labelled(REASON));
  });

  it.each([
    ['Empezar viaje', 'startRide', 11_000, 'El servicio está tardando en responder. Estamos comprobando si el viaje ha empezado…'],
    ['Cancelar reserva', 'cancelReservation', 0, ''],
  ] as const)('during «%s», how the reservation is waits for that to end', async (name, operation, ms, meanwhile) => {
    const { named, sent, status, time } = await openReservation({ [operation]: hangingReply });
    visibility('hidden');
    await time.advance(30_000);
    await press(named(name));
    await time.advance(ms);
    const asked = sent('getReservation').length;

    visibility('visible');
    await settle();

    expect(sent('getReservation')).toHaveLength(asked + 1);
    expect(status()).toBe(meanwhile);
    await time.advance(40_000);
    expect(status()).toBe('La reserva sigue activa.');
  });

  it('replaces the previous watch, so that the service is asked once, and offers nothing', async () => {
    const { named, sent, time } = await openReservation();
    visibility('hidden');
    await time.advance(30_000);
    visibility('visible');
    await settle();
    expect(named('Volver a comprobar')).toBeUndefined();
    const asked = sent('getReservation').length;

    await time.advance(TEN_MINUTES - 30_000);

    expect(sent('getReservation')).toHaveLength(asked + 1);
  });

  it('leaving the screen stops watching the tab', async () => {
    const listen = vi.spyOn(document, 'addEventListener');
    const { address } = await openReservation();
    const options = listen.mock.calls.find(([type]) => type === 'visibilitychange')?.[2] as AddEventListenerOptions;
    expect(options.signal?.aborted).toBe(false);

    address.goTo('#/historial');
    await settle();

    expect(options.signal?.aborted).toBe(true);
  });

  it('at once, or after leaving the screen, asks nothing', async () => {
    const { address, sent, time } = await openReservation();
    const asked = sent('getReservation').length;

    // Lo que cuenta es el tiempo fuera, no el que lleva abierta la pantalla.
    await time.advance(60_000);
    visibility('hidden');
    await time.advance(29_000);
    visibility('visible');
    await settle();
    expect(sent('getReservation')).toHaveLength(asked);
    visibility('hidden');
    address.goTo('#/historial');
    await time.advance(60_000);
    visibility('visible');
    await settle();

    expect(sent('getReservation')).toHaveLength(asked);
  });
});

describe('starting the ride', () => {
  it('sends the reservation once and replaces this screen by the ride', async () => {
    const { named, sent, address, services } = await openReservation();
    services.startRide = () => json(201, activeRide());
    services.getRide = () => json(200, activeRide());
    const button = named('Empezar viaje');

    button.click();
    button.click();
    await settle();

    expect(sent('startRide').map(({ init }) => JSON.parse(String(init.body)))).toEqual([{ vehicleId: 'veh-0042', reservationId: 'res-0123' }]);
    expect(address.history).toEqual(['#/viaje']);
  });

  it('a reservation that is no longer valid shows what became of it', async () => {
    const { named, status, notices, services } = await openReservation();
    services.startRide = () => problem(409, 'invalid-state-transition', { currentState: 'EXPIRED', action: 'START_RIDE' });
    services.getReservation = () => json(200, expiredReservation());

    await press(named('Empezar viaje'));

    expect(notices()[0]).toContain('Esa acción ya no es posible');
    expect(status()).toContain('ha caducado');
  });

  it('a reservation that turns out to be still active says so, and only once', async () => {
    const { main, named, status, services, time } = await openReservation();
    services.startRide = () => problem(409, 'invalid-state-transition', { currentState: 'EXPIRED', action: 'START_RIDE' });

    await press(named('Empezar viaje'));
    expect(status()).toBe('La reserva sigue activa.');
    await time.advance(TEN_MINUTES);
    expect(status()).toBe('Se ha agotado el tiempo. Estamos comprobando la reserva…');
    const written = main().querySelector('.trip-status')?.firstChild;

    await time.advance(10_000);

    expect(main().querySelector('.trip-status')?.firstChild).toBe(written);
  });

  it('a start in doubt says so, and stops saying it when it is refused', async () => {
    const { named, status, services, time } = await openReservation();
    services.startRide = () => problem(409, 'concurrent-update');

    await press(named('Empezar viaje'));
    expect(status()).toBe('El servicio está tardando en responder. Estamos comprobando si el viaje ha empezado…');
    await time.advance(8000);

    expect(status()).toBe('');
  });

  it('a start refused at once does not take back how much time is left', async () => {
    const { named, status, services, time } = await openReservation();
    services.startRide = () => problem(404, 'not-found');
    await time.advance(TEN_MINUTES - 300_000);

    await press(named('Empezar viaje'));

    expect(status()).toBe('Quedan 5 minutos de reserva.');
  });

  it('a refusal that arrives when the reservation has already closed does not hide how it ended', async () => {
    const { named, status, services, time } = await openReservation({
      getReservation: () => json(200, activeReservation({ expiresAt: '2026-12-01T09:00:02.000Z' })),
    });
    services.startRide = () => problem(409, 'concurrent-update');
    await press(named('Empezar viaje'));
    services.getReservation = () => json(200, expiredReservation());

    await time.advance(9000);

    expect(status()).toContain('ha caducado');
  });

  it.each([
    ['its doubt', 11_000],
    ['its result', 60_000],
  ])('if the reservation expires while the ride is being started, %s does not hide it', async (_name, ms) => {
    const { main, named, status, services, time } = await openReservation({ startRide: hangingReply });
    await time.advance(TEN_MINUTES - 5000);
    services.getReservation = () => json(200, expiredReservation());
    services.listReservations = () => json(200, page([]));

    await press(named('Empezar viaje'));
    await time.advance(ms);

    expect(status()).toBe('La reserva ha caducado y el vehículo vuelve a estar libre.');
    expect(main().querySelector('[aria-busy]')).toBeNull();
  });

  it('if another reservation replaces it while the ride is being started, that one can be used', async () => {
    const { labelled, main, named, sent, status, services, time } = await openReservation({ startRide: hangingReply });
    await time.advance(TEN_MINUTES - 1000);
    services.getReservation = ({ url }) => json(200, url.endsWith('/res-9') ? OTHER : cancelledReservation());
    services.listReservations = () => json(200, page([OTHER]));
    await press(named('Empezar viaje'));

    await time.advance(11_000);

    expect(status()).toBe('La reserva anterior ya no estaba activa. Esta es otra que tienes en marcha.');
    expect(main().querySelector('[aria-busy]')).toBeNull();
    expect(labelled(REASON)).toMatchObject({ disabled: false });
    services.cancelReservation = hangingReply;
    await press(named('Cancelar reserva'));
    expect(sent('cancelReservation').map(({ url }) => url)).toEqual([expect.stringContaining('/res-9/')]);
  });

  it.each([
    ['Empezar viaje', 'startRide'],
    ['Cancelar reserva', 'cancelReservation'],
  ] as const)('if «%s» is refused when another reservation has replaced it, its error is not shown over that one', async (name, operation) => {
    let answer: (response: Response) => void = () => undefined;
    const { headings, named, notices, status, services, time } = await openReservation({
      [operation]: () => new Promise<Response>((resolve) => (answer = resolve)),
    });
    await time.advance(TEN_MINUTES - 1000);
    services.getReservation = ({ url }) => json(200, url.endsWith('/res-9') ? OTHER : cancelledReservation());
    services.listReservations = () => json(200, page([OTHER]));
    await press(named(name));
    await time.advance(1000);
    expect(headings()).toContain('H2 Patinete veh-0009');

    answer(problem(404, 'not-found'));
    await settle();

    expect(notices()).toEqual([]);
    expect(status()).toBe('La reserva anterior ya no estaba activa. Esta es otra que tienes en marcha.');
    services[operation] = () => problem(404, 'not-found');
    await press(named(name));
    expect(notices()).toHaveLength(1);
  });

  it('a vehicle that cannot be used leaves the reservation there, to cancel it', async () => {
    const { named, notices, address, services } = await openReservation();
    services.startRide = () => problem(409, 'vehicle-not-available', { vehicleId: 'veh-0042', currentState: 'LOW_BATTERY' });

    await press(named('Empezar viaje'));

    expect(notices()[0]).toContain('Ese vehículo ya no está disponible.');
    expect(address.read()).toBe('#/reserva');
    expect(named('Cancelar reserva')).toMatchObject({ disabled: false });
  });
});

describe('cancelling', () => {
  it.each([
    ['', undefined],
    ['   ', undefined],
    ['  Llueve  ', { reason: 'Llueve' }],
  ])('with the reason «%s» sends %j and goes back to the vehicles', async (written, body) => {
    const { named, labelled, sent, address, notices, root, services } = await openReservation();
    // El listado va con retraso y la sigue dando por activa; la lectura por id, no.
    services.cancelReservation = () => {
      services.getReservation = () => json(200, cancelledReservation());
      return json(200, cancelledReservation());
    };
    labelled(REASON).value = written;

    await press(named('Cancelar reserva'));

    const [call] = sent('cancelReservation');
    expect(call.init.body && JSON.parse(String(call.init.body))).toEqual(body);
    expect(headersOf(call)['Idempotency-Key']).toBeTruthy();
    expect(address.read()).toBe('#/vehiculos');
    expect(notices()[0]).toContain('Reserva cancelada.');
    expect(root.querySelector('nav')?.textContent).not.toContain('Mi reserva');
  });

  it.each([
    ['x'.repeat(281), '280'],
    ['SYSTEM_COMPENSATION: ride-9', 'Ese motivo está reservado para el sistema'],
  ])('the reason «%s», which the service would reject, is explained in its field and not sent', async (reason, explanation) => {
    const { main, named, labelled, sent } = await openReservation();
    labelled(REASON).value = reason;

    await press(named('Cancelar reserva'));

    expect(sent('cancelReservation')).toEqual([]);
    expect(labelled(REASON).getAttribute('aria-invalid')).toBe('true');
    expect(main().querySelector('#reservation-reason-error')?.textContent).toContain(explanation);
    expect(document.activeElement).toBe(labelled(REASON));
  });

  it('when it is no longer active, goes to the ride it became', async () => {
    const { named, address, services } = await openReservation();
    services.cancelReservation = () => problem(409, 'invalid-state-transition', { currentState: 'CONVERTED', action: 'CANCEL' });
    services.getReservation = () => json(200, convertedReservation());
    services.getRide = () => json(200, activeRide());

    await press(named('Cancelar reserva'));

    expect(address.read()).toBe('#/viaje');
  });

  it('when it had expired, says so', async () => {
    const { main, named, status, services } = await openReservation();
    services.cancelReservation = () => problem(409, 'invalid-state-transition', { currentState: 'EXPIRED', action: 'CANCEL' });
    services.getReservation = () => json(200, expiredReservation());

    await pressLosingFocus(named('Cancelar reserva'));

    expect(status()).toContain('ha caducado');
    expect(document.activeElement).toBe(main().querySelector('.trip-panel'));
  });

  it('after a failed check, how it ended leaves nothing to check again', async () => {
    const { named, status, services, time } = await openReservation();
    services.getReservation = () => problem(403, 'forbidden');
    await time.advance(TEN_MINUTES);
    expect(named('Volver a comprobar')).toBeDefined();
    services.cancelReservation = () => problem(409, 'invalid-state-transition', { currentState: 'EXPIRED', action: 'CANCEL' });
    services.getReservation = () => json(200, expiredReservation());

    await press(named('Cancelar reserva'));

    expect(status()).toContain('ha caducado');
    expect(named('Volver a comprobar')).toBeUndefined();
  });

  it('when it cannot be cancelled, shows the error and says how the reservation is', async () => {
    const { named, notices, status, services } = await openReservation();
    services.cancelReservation = () => problem(409, 'concurrent-update');

    await pressLosingFocus(named('Cancelar reserva'));

    expect(notices()[0]).toContain('Se ha guardado otro cambio a la vez.');
    expect(status()).toBe('La reserva sigue activa.');
    expect(document.activeElement).toBe(named('Cancelar reserva'));
  });
});

it.each([
  ['Empezar viaje', 'startRide'],
  ['Cancelar reserva', 'cancelReservation'],
] as const)('leaving during «%s» cancels it', async (name, operation) => {
  const { address, named, notices, sent } = await openReservation({ [operation]: hangingReply });
  await press(named(name));

  address.goTo('#/historial');
  await settle();

  expect(sent(operation).map(({ init }) => init.signal?.aborted)).toEqual([true]);
  expect(notices()).toEqual([]);
});

it('a cancellation that ends when the watch has already seen the end does not close it again', async () => {
  let answer: (response: Response) => void = () => undefined;
  const { address, named, notices, status, services, time } = await openReservation({
    getReservation: () => json(200, activeReservation({ expiresAt: '2026-12-01T09:00:01.000Z' })),
    cancelReservation: () => new Promise<Response>((resolve) => (answer = resolve)),
  });
  await press(named('Cancelar reserva'));
  services.getReservation = () => json(200, expiredReservation());
  await time.advance(1000);
  expect(status()).toContain('ha caducado');

  answer(json(200, cancelledReservation()));
  await settle();

  expect([address.read(), notices()]).toEqual(['#/reserva', []]);
});

describe('without an active reservation', () => {
  it('says so, with a way out', async () => {
    const { main, named, notices } = await openApp({ at: '#/reserva' });

    expect(main().textContent).toContain('No tienes ninguna reserva activa.');
    expect(named('Buscar un vehículo').getAttribute('href')).toBe('#/vehiculos');
    expect(notices()).toEqual([]);
  });

  it('during a ride leads to it, even if the reservation is still ACTIVE', async () => {
    const { address } = await openReservation({
      listRides: () => json(200, page([activeRide()])),
      getRide: () => json(200, activeRide()),
    });

    expect(address.read()).toBe('#/viaje');
  });
});

it('leaving stops the clock, the checks and the requests', async () => {
  const { address, calls, screenTasks, time } = await openReservation();
  address.goTo('#/historial');
  await settle();
  const before = calls.length;

  await time.advance(TEN_MINUTES + 60_000);

  expect(calls).toHaveLength(before);
  expect(screenTasks()).toBe(0);
});
