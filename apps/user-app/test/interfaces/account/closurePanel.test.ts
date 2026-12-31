/** La baja en la pantalla del perfil: confirmación, avisos de cada paso, lo que la impide y cómo se retoma. */
import { afterEach, describe, expect, it } from 'vitest';
import { hangingReply, json, noContent, problem, settle, type Reply } from '../../doubles';
import { account, activeReservation, activeRide, cancelledReservation, convertedReservation, CORRELATION_ID, expiredReservation, jwt, page, profile, USER_ID } from '../../fixtures';
import { operationOf, SESSION_WATCH, start, type Backend, type Start } from './harness';

const ERASE = 'DELETE /profiles/me';
const CLOSE = 'DELETE /auth/me';
const CONFIRM = 'Sí, dar de baja mi cuenta';
const ADMIN = jwt({ roles: ['user', 'admin'] });
const HALF_DONE = 'Termina la baja de tu cuenta';

const open = (backend: Backend = {}, more: Partial<Start> = {}) => start({ at: '#/perfil', saved: jwt(), backend, ...more });
type App = Awaited<ReturnType<typeof open>>;

const deletions = ({ operations }: App) => operations().filter((operation) => operation.startsWith('DELETE'));
const heading = ({ main }: App) => main().querySelector('h2')?.textContent;
const progress = ({ main }: App) => main().querySelector('.closure > [role="status"]')?.textContent;
const down = (): Reply[] => Array.from({ length: 3 }, () => problem(503, 'dependency-unavailable'));
/** Una respuesta solo se puede leer una vez, y estas se usan en varios casos. */
const cloned = (backend: Record<string, Response[]>): Backend =>
  Object.fromEntries(Object.entries(backend).map(([operation, replies]) => [operation, replies.map((reply) => reply.clone())]));
const confirm = async (app: App) => {
  await app.press('Darme de baja');
  await app.press(CONFIRM);
};

afterEach(() => document.body.replaceChildren());

describe('closing the account', () => {
  it('asks first, with the focus in the question and not in the button that confirms', async () => {
    const app = await open();
    expect(app.buttons()).not.toContain(CONFIRM);

    await app.press('Darme de baja');
    expect(document.activeElement?.textContent).toContain('¿Seguro que quieres darte de baja?');
    expect(deletions(app)).toEqual([]);
    await app.press('No, volver');

    expect(app.buttons()).not.toContain(CONFIRM);
    expect(document.activeElement).toBe(app.button('Darme de baja'));
  });

  it('brings the question into view together with its buttons', async () => {
    const app = await open();

    await app.press('Darme de baja');

    expect(app.broughtIntoView).toEqual([[expect.stringMatching(/¿Seguro.*Sí, dar de baja mi cuenta.*No, volver/), { block: 'nearest' }]]);
  });

  it('erases the profile, then the account, and says goodbye', async () => {
    const app = await open();

    await confirm(app);

    expect(deletions(app)).toEqual([ERASE, CLOSE]);
    expect([app.address.read(), app.core.session.current(), app.isMarked()]).toEqual(['#/entrar', null, false]);
    expect(app.notices()[0]).toContain('Tu cuenta se ha dado de baja.');
    expect(app.operations().join()).not.toContain('/users');
  });

  it('announces each step as it finishes', async () => {
    const reservation = activeReservation();
    const app = await open({
      'GET /reservations': [json(200, page([])), json(200, page([reservation]))],
      'GET /reservations/res-0123': [json(200, reservation), json(200, cancelledReservation())],
      'POST /reservations/res-0123/cancel': [json(200, cancelledReservation())],
      [CLOSE]: [hangingReply],
    });

    await confirm(app);

    expect(progress(app)).toBe('Reserva cancelada. Perfil borrado.');
  });

  it('announces it outside of what is marked as busy, where screen readers would not say it', async () => {
    const app = await open({ [CLOSE]: [hangingReply] });
    const region = app.main().querySelector('.closure > [role="status"]')!;
    const announced: Array<[string | null, boolean]> = [];
    new MutationObserver(() => announced.push([region.textContent, region.closest('[aria-busy="true"]') !== null])).observe(region, {
      childList: true,
    });

    await confirm(app);

    expect(announced).toEqual([['Comprobando si puedes darte de baja…', false], ['Perfil borrado.', false]]);
    expect(app.main().querySelector('.closure > [role="alert"]')?.closest('[aria-busy="true"]')).toBeNull();
    expect(app.main().querySelectorAll('.closure [aria-busy="true"]')).toHaveLength(1);
  });

  it('its section is named after what it offers', async () => {
    const app = await open();
    const named = () => document.getElementById(app.main().querySelector('.closure')?.getAttribute('aria-labelledby') ?? '')?.textContent;

    expect(named()).toBe('Dar de baja la cuenta');
  });

  it('nothing else can be used in the meantime, and it can again afterwards', async () => {
    let answer: (response: Response) => void = () => undefined;
    const app = await open({ [ERASE]: [() => new Promise<Response>((resolve) => (answer = resolve))] });
    app.fill({ 'Nombre completo': 'Ana' });
    await confirm(app);

    await app.press('Guardar');
    expect(app.operations()).not.toContain('PATCH /profiles/me');
    expect(app.button('Guardar').matches(':disabled')).toBe(true);
    answer(problem(403, 'forbidden'));
    await settle();

    expect(app.button('Guardar').matches(':disabled')).toBe(false);
    expect(document.activeElement).toBe(app.button(CONFIRM));
    expect(app.control('Nombre completo').value).toBe('Ana');
  });

  it('nor can a save that was running unlock the form', async () => {
    let saved: (response: Response) => void = () => undefined;
    const app = await open({ 'PATCH /profiles/me': [() => new Promise<Response>((resolve) => (saved = resolve))], [ERASE]: [hangingReply] });
    app.fill({ 'Nombre completo': 'Ana' });
    await app.press('Guardar');
    await confirm(app);

    saved(json(200, profile({ fullName: 'Ana', version: 3 })));
    await settle();

    expect(app.button('Guardar').matches(':disabled')).toBe(true);
  });

  it('looking for the profile again cannot take away the result of the closure', async () => {
    let answer: (response: Response) => void = () => undefined;
    const app = await open(
      {
        'GET /profiles/me': Array.from({ length: 6 }, () => problem(404, 'not-found')),
        'GET /users': [() => new Promise<Response>((resolve) => (answer = resolve))],
      },
      { saved: ADMIN },
    );
    await app.time.advance(15_000);
    await app.press('Terminar la baja');
    await app.press(CONFIRM);

    await app.press('Volver a intentarlo');
    answer(json(200, page([account({ roles: ['user', 'admin'] })])));
    await settle();

    expect(app.alert()).toContain('última cuenta administradora activa');
    expect(app.alert()).not.toContain('ya está borrado');
    expect(deletions(app)).toEqual([]);
  });

  it('a double click does it once', async () => {
    const app = await open({ [ERASE]: [hangingReply] });
    await app.press('Darme de baja');

    app.button(CONFIRM).click();
    app.button(CONFIRM).click();
    await settle();

    expect(deletions(app)).toEqual([ERASE]);
  });

  it('is blocked by an active ride, with a link to it', async () => {
    const app = await open({
      'GET /rides': [json(200, page([])), json(200, page([activeRide()]))],
      'GET /rides/ride-0456': [json(200, activeRide())],
    });

    await confirm(app);

    expect(app.alert()).toContain('Tienes un viaje en curso');
    expect(app.main().querySelector('[role="alert"] a')?.getAttribute('href')).toBe('#/viaje');
    expect(deletions(app)).toEqual([]);
    expect([progress(app), app.isMarked()]).toEqual(['', false]);
    expect(app.broughtIntoView.at(-1)).toEqual([app.alert(), { block: 'nearest' }]);
  });

  it.each([
    ['CONVERTED', convertedReservation()],
    ['CANCELLED', cancelledReservation({ cancellationReason: 'SYSTEM_COMPENSATION: ride ride-0456 started on another vehicle' })],
    ['EXPIRED', expiredReservation()],
  ])('is blocked by the ride that ended the reservation (%s), even if it takes a while to be listed', async (currentState, ended) => {
    const nothing = json(200, page([]));
    const app = await open({
      'GET /reservations': [json(200, page([])), json(200, page([activeReservation()]))],
      'GET /reservations/res-0123': [json(200, activeReservation()), ...Array.from({ length: 4 }, () => json(200, ended))],
      'POST /reservations/res-0123/cancel': [problem(409, 'invalid-state-transition', { currentState, action: 'CANCEL' })],
      'GET /rides': [nothing, nothing.clone(), nothing.clone(), nothing.clone(), json(200, page([activeRide()]))],
      'GET /rides/ride-0456': Array.from({ length: 3 }, () => json(200, activeRide())),
    });

    await confirm(app);
    await app.time.advance(5000);

    expect(app.alert()).toContain('Tienes un viaje en curso');
    expect(deletions(app)).toEqual([]);
  });

  it('is blocked at the first attempt by the ride the reservation became, even if it is never listed', async () => {
    const app = await open({
      'GET /reservations': [json(200, page([])), json(200, page([activeReservation()]))],
      'GET /reservations/res-0123': [json(200, activeReservation()), json(200, convertedReservation())],
      'POST /reservations/res-0123/cancel': [problem(409, 'invalid-state-transition', { currentState: 'CONVERTED', action: 'CANCEL' })],
      'GET /rides/ride-0456': [json(200, activeRide())],
    });

    await confirm(app);
    await app.time.advance(5000);

    expect(app.alert()).toContain('Tienes un viaje en curso');
    expect([deletions(app), app.notices()]).toEqual([[], []]);
  });

  it('stops if the reservation has just ended and no ride appears; the second time it goes on', async () => {
    const app = await open({
      'GET /reservations': [json(200, page([])), json(200, page([activeReservation()]))],
      'GET /reservations/res-0123': [json(200, activeReservation()), json(200, expiredReservation()), json(200, expiredReservation())],
      'POST /reservations/res-0123/cancel': [problem(409, 'invalid-state-transition', { currentState: 'EXPIRED', action: 'CANCEL' })],
    });

    await confirm(app);
    await app.time.advance(5000);
    expect(app.notices()[0]).toContain('Tu reserva acaba de terminar. Vuelve a intentarlo.');
    expect([deletions(app), app.isMarked()]).toEqual([[], false]);
    await app.press(CONFIRM);

    expect(deletions(app)).toEqual([ERASE, CLOSE]);
    expect(app.address.read()).toBe('#/entrar');
  });

  it('does not go on if the trip cannot be checked', async () => {
    const app = await open({ 'GET /rides': [json(200, page([])), ...down()] });

    await confirm(app);
    await app.time.advance(5000);

    expect(app.notices()[0]).toContain('El servicio no responde');
    expect(deletions(app)).toEqual([]);
    expect(document.activeElement).toBe(app.button(CONFIRM));
  });
});

describe('the last admin', () => {
  it('is told so before anything is erased', async () => {
    const app = await open({ 'GET /users': [json(200, page([account({ roles: ['user', 'admin'] })]))] }, { saved: ADMIN });

    await confirm(app);

    expect(app.alert()).toContain('última cuenta administradora activa');
    expect(app.alert()).toContain('En este intento no se ha borrado nada');
    expect(deletions(app)).toEqual([]);
  });

  it('if the service finds out at the last step, is told the truth and can still leave', async () => {
    const app = await open({ [CLOSE]: [problem(409, 'last-admin')] });

    await confirm(app);

    expect(heading(app)).toBe(HALF_DONE);
    expect(app.alert()).toContain('Tu perfil ya está borrado, pero tu cuenta sigue abierta');
    expect(app.alert()).toContain(CORRELATION_ID);
    await app.press('Salir');
    expect(app.address.read()).toBe('#/entrar');
  });
});

describe('leaving in the middle of the closure', () => {
  const reserved = {
    'GET /reservations': [json(200, page([])), json(200, page([activeReservation()]))],
    'GET /reservations/res-0123': [json(200, activeReservation())],
  };
  const CANCEL = 'POST /reservations/res-0123/cancel';

  it.each<[string, () => Backend, Partial<Start>?]>([
    ['GET /rides', () => ({ 'GET /rides': [json(200, page([])), hangingReply] })],
    ['GET /users', () => ({ 'GET /users': [hangingReply] }), { saved: ADMIN }],
    [CANCEL, () => ({ ...cloned(reserved), [CANCEL]: [hangingReply] })],
    [ERASE, () => ({ [ERASE]: [hangingReply] })],
  ])('cancels %s and does not go on', async (operation, backend, more) => {
    const app = await open(backend(), more);
    await confirm(app);
    const pending = app.calls.at(-1)!;
    expect([operationOf(pending), pending.init.signal?.aborted]).toEqual([operation, false]);
    const before = app.calls.length;

    app.address.goTo('#/historial');
    await settle();

    expect(pending.init.signal?.aborted).toBe(true);
    expect([app.calls.length, app.time.pendingTasks(), app.notices()]).toEqual([before, SESSION_WATCH, []]);
  });

  it('stops waiting for a ride', async () => {
    const converted = problem(409, 'invalid-state-transition', { currentState: 'CANCELLED', action: 'CANCEL' });
    const app = await open({ ...cloned(reserved), [CANCEL]: [converted] });
    await confirm(app);
    expect(app.time.pendingTasks()).toBe(SESSION_WATCH + 1);
    const before = app.calls.length;

    app.address.goTo('#/historial');
    await settle();
    expect(app.time.pendingTasks()).toBe(SESSION_WATCH);
    await app.time.advance(10_000);

    expect(app.calls).toHaveLength(before);
  });

  it('cancels the check of whether the closure can be left', async () => {
    const app = await open({ 'GET /profiles/me': [hangingReply] }, { marked: true });
    await app.press('Conservar mi cuenta');
    const reading = app.calls.at(-1)!;

    app.address.goTo('#/viaje');
    await settle();

    expect([reading.init.signal?.aborted, app.time.pendingTasks(), app.isMarked()]).toEqual([true, SESSION_WATCH, true]);
  });
});

describe('a closure left half done', () => {
  const halfDone = async () => {
    const app = await open({ [CLOSE]: down() });
    await confirm(app);
    await app.time.advance(5000);
    return app;
  };

  it('leaves only the way to finish it, with the reason and the focus there', async () => {
    const app = await halfDone();

    expect(app.notices()[0]).toContain(CORRELATION_ID);
    expect(app.buttons()).toEqual(['Terminar la baja', 'Conservar mi cuenta']);
    expect(document.activeElement?.textContent).toBe(HALF_DONE);
    expect(progress(app)).toBe('Perfil borrado.');
    await app.press('Terminar la baja');

    expect([app.address.read(), app.isMarked()]).toEqual(['#/entrar', false]);
  });

  it('is resumed after reloading, from any screen and without asking for the profile', async () => {
    const { storage } = await halfDone();

    const app = await start({ at: '#/historial', storage });

    expect([app.address.read(), heading(app)]).toEqual(['#/perfil', HALF_DONE]);
    expect(app.operations()).not.toContain('GET /profiles/me');
    await app.press('Terminar la baja');
    expect(deletions(app)).toEqual([ERASE, CLOSE]);
    expect(app.address.read()).toBe('#/entrar');
  });

  it('is still pending even if another tab leaves the closure while the profile is being erased', async () => {
    let erased: (response: Response) => void = () => undefined;
    const app = await open({ [ERASE]: [() => new Promise<Response>((resolve) => (erased = resolve))], [CLOSE]: down() });
    await confirm(app);
    app.core.closureMarks.clear(USER_ID);

    erased(noContent());
    await app.time.advance(5000);

    expect([app.isMarked(), heading(app)]).toEqual([true, HALF_DONE]);
  });

  it('is not left when the service refuses to erase the profile: everything stays as it was', async () => {
    const app = await open({ [ERASE]: [problem(403, 'forbidden')] });

    await confirm(app);

    expect(app.notices()[0]).toContain('No tienes permiso');
    expect([app.isMarked(), heading(app)]).toEqual([false, 'Dar de baja la cuenta']);
    expect(app.control('Nombre completo').value).toBe('Laura Santana');
  });

  it('can be left if the profile turns out to be there, after saying that it is being checked', async () => {
    const app = await open({}, { marked: true });

    await app.press('Conservar mi cuenta');
    expect(progress(app)).toContain('Comprobando si tu perfil sigue ahí');
    expect(app.isMarked()).toBe(true);
    await app.time.advance(5000);

    expect(app.notices()[0]).toContain('Has dejado la baja: al comprobarlo, tu perfil seguía ahí.');
    expect(app.control('Nombre completo').value).toBe('Laura Santana');
    expect(app.main().contains(document.activeElement)).toBe(true);
    expect(app.isMarked()).toBe(false);
  });

  it.each([
    ['is not there', [problem(404, 'not-found')]],
    ['is erased late by the request that was cut', [json(200, profile()), problem(404, 'not-found')]],
  ])('but not if the profile %s, without claiming more than that', async (_name, reads) => {
    const app = await open({ 'GET /profiles/me': reads }, { marked: true });

    await app.press('Conservar mi cuenta');
    await app.time.advance(5000);

    expect(app.alert()).toBe('Tu perfil no aparece, así que no se puede dejar la baja: solo queda terminarla.');
    expect([progress(app), app.isMarked(), heading(app)]).toEqual(['', true, HALF_DONE]);
  });

  it('is no longer offered as pending if another tab has left it, and says what has happened', async () => {
    const app = await open(
      { 'GET /rides': [json(200, page([])), json(200, page([activeRide()]))], 'GET /rides/ride-0456': [json(200, activeRide())] },
      { marked: true },
    );
    app.core.closureMarks.clear(USER_ID);

    await app.press('Terminar la baja');

    expect([heading(app), app.control('Nombre completo').value]).toEqual(['Dar de baja la cuenta', 'Laura Santana']);
    expect(app.alert()).toContain('Tienes un viaje en curso');
    expect(app.main().contains(document.activeElement)).toBe(true);
  });

  it('does not say what is not known: neither that the profile is erased nor what will happen on this device', async () => {
    const app = await open({}, { marked: true });

    expect(app.main().textContent).toContain('no consta que terminara');
    expect(app.main().textContent).not.toMatch(/borrado|al volver a entrar/);
  });

  it('a ride started elsewhere can be finished, and then the closure is resumed', async () => {
    const app = await open(
      { 'GET /rides': [json(200, page([])), json(200, page([activeRide()]))], 'GET /rides/ride-0456': [json(200, activeRide())] },
      { marked: true },
    );
    await app.press('Terminar la baja');
    const visit = async (link: string) => {
      app.address.goTo(link);
      await settle();
      return app.title();
    };

    expect(await visit(app.main().querySelector<HTMLAnchorElement>('[role="alert"] a')!.getAttribute('href')!)).toBe('Pantalla /viaje');
    expect(await visit('#/historial/viajes/ride-0456')).toBe('Pantalla /historial/viajes/:id');
    for (const link of ['#/', '#/historial', '#/incidencias']) {
      expect(await visit(link)).toBe('Perfil');
      expect(heading(app)).toBe(HALF_DONE);
    }
  });

  it('leaving in the middle cancels the request and comes back to finish it', async () => {
    const app = await open({ [CLOSE]: [hangingReply] });
    await confirm(app);
    const closing = app.calls.at(-1);

    app.address.goTo('#/historial');
    await settle();

    expect(closing?.init.signal?.aborted).toBe(true);
    expect([app.address.read(), heading(app)]).toEqual(['#/perfil', HALF_DONE]);
  });
});
