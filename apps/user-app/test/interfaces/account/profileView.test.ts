/** Perfil: la espera tras el alta, el formulario y que nunca se pierda lo escrito. */
import { afterEach, describe, expect, it } from 'vitest';
import type { ProfileChanges, ProfileUpdate } from '../../../src/domain/profile';
import { hangingReply, json, problem, settle, type Call, type Reply } from '../../doubles';
import { CORRELATION_ID, jwt, profile } from '../../fixtures';
import { SESSION_WATCH, start, type Backend } from './harness';

const GET = 'GET /profiles/me';
const PATCH = 'PATCH /profiles/me';
const NAME = 'Nombre completo';
const PHONE = 'Teléfono (opcional)';

const open = (backend: Backend = {}) => start({ at: '#/perfil', saved: jwt(), backend });
type App = Awaited<ReturnType<typeof open>>;

const updatesOf = ({ calls }: App) =>
  calls.filter(({ init }) => init.method === 'PATCH').map(({ init }) => JSON.parse(String(init.body)) as unknown);
const notYet = (times: number) => Array.from({ length: times }, () => problem(404, 'not-found'));

afterEach(() => document.body.replaceChildren());

describe('the profile', () => {
  it('shows the data, with the email read-only and the zones by name', async () => {
    const { control } = await open();

    expect([NAME, 'Correo', PHONE].map((label) => control(label).value)).toEqual(['Laura Santana', 'laura@example.com', '+34 612 345 678']);
    expect(control('Correo').readOnly).toBe(true);
    const [vehicle, zone] = ['Vehículo preferido', 'Zona habitual'].map((label) => control<HTMLSelectElement>(label));
    expect([vehicle.selectedOptions[0].text, zone.selectedOptions[0].text]).toEqual(['Patinete', 'Campus de Tafira (ULPGC)']);
    expect([...zone.options].map(({ text }) => text)).toEqual(['Sin zona habitual', 'Campus de Tafira (ULPGC)', 'Vegueta']);
    expect(control('Recibir avisos').checked).toBe(true);
  });

  it('saves only what changes, with the version, and goes on from the saved profile', async () => {
    const app = await open({
      [PATCH]: [json(200, profile({ phone: null, homeZoneId: 'vegueta', version: 3 })), json(200, profile({ version: 4 }))],
    });
    app.fill({ [PHONE]: ' ', 'Zona habitual': 'vegueta' });

    await app.press('Guardar');
    expect(updatesOf(app)).toEqual([{ phone: null, homeZoneId: 'vegueta', version: 2 }]);
    expect(app.notices()[0]).toContain('Perfil guardado.');
    expect(document.activeElement).toBe(app.button('Guardar'));
    app.control('Recibir avisos').click();
    await app.press('Guardar');

    expect(updatesOf(app)[1]).toEqual({ notificationsEnabled: false, version: 3 });
  });

  it('without changes sends nothing and says so', async () => {
    const app = await open();

    await app.press('Guardar');

    expect(updatesOf(app)).toEqual([]);
    expect(app.notices()[0]).toContain('No hay cambios que guardar.');
  });

  it('checks the name and the phone', async () => {
    const app = await open();
    app.fill({ [NAME]: ' ', [PHONE]: '12' });

    await app.press('Guardar');

    expect(app.errorOf(NAME)).toBe('Este dato es obligatorio');
    expect(app.errorOf(PHONE)).toContain('teléfono válido');
    expect(document.activeElement).toBe(app.control(NAME));
    expect(updatesOf(app)).toEqual([]);
  });

  it('takes a zone that no longer exists to its field', async () => {
    const errors = [{ field: 'homeZoneId', message: "Zone 'vegueta' does not exist" }];
    const app = await open({ [PATCH]: [problem(400, 'validation', { errors })] });
    app.fill({ 'Zona habitual': 'vegueta' });

    await app.press('Guardar');

    expect(app.errorOf('Zona habitual')).toContain('El servicio no ha aceptado este dato');
  });

  it('takes to its field any other data that the service rejects', async () => {
    const errors = [{ field: 'notificationsEnabled', message: 'must be a boolean' }];
    const app = await open({ [PATCH]: [problem(400, 'validation', { errors })] });
    app.control('Recibir avisos').click();

    await app.press('Guardar');

    expect(app.errorOf('Recibir avisos')).toContain('El servicio no ha aceptado este dato');
    expect(app.notices()).toEqual([]);
  });

  it('can be edited even if the zones fail, and they can be asked for again', async () => {
    const app = await open({ 'GET /zones': [problem(400, 'validation')], [PATCH]: [json(200, profile({ fullName: 'Ana', version: 3 }))] });
    expect(app.control<HTMLSelectElement>('Zona habitual').value).toBe('tafira');
    app.fill({ [NAME]: 'Ana' });
    await app.press('Guardar');
    expect(updatesOf(app)).toEqual([{ fullName: 'Ana', version: 2 }]);

    await app.press('Reintentar');

    expect(app.control<HTMLSelectElement>('Zona habitual').options).toHaveLength(3);
    expect(app.control<HTMLSelectElement>('Zona habitual').value).toBe('tafira');
  });

  it('a zone chosen before they arrive is kept', async () => {
    let answer: (response: Response) => void = () => undefined;
    const app = await open({ 'GET /zones': [() => new Promise<Response>((resolve) => (answer = resolve))] });
    app.fill({ 'Zona habitual': '' });

    answer(json(200, { items: [] }));
    await settle();

    expect(app.control<HTMLSelectElement>('Zona habitual').value).toBe('');
  });

  it('a double click saves once', async () => {
    const app = await open({ [PATCH]: [hangingReply] });
    app.fill({ [NAME]: 'Ana' });

    app.button('Guardar').click();
    app.button('Guardar').click();
    await settle();

    expect(updatesOf(app)).toHaveLength(1);
  });

  it.each<[string, Backend]>([
    ['the save', { [PATCH]: [hangingReply] }],
    ['the check after a doubtful save', { [GET]: [json(200, profile()), hangingReply], [PATCH]: [problem(503, 'dependency-unavailable')] }],
  ])('leaving the screen cancels %s and leaves nothing running', async (_name, backend) => {
    const app = await open(backend);
    app.fill({ [NAME]: 'Ana' });
    await app.press('Guardar');
    const pending = app.calls.at(-1)!;
    const before = app.calls.length;
    expect(pending.init.signal?.aborted).toBe(false);

    app.address.goTo('#/historial');
    await settle();

    // Antes de que venza el plazo de la petición, que también la abortaría.
    expect(pending.init.signal?.aborted).toBe(true);
    expect(app.time.pendingTasks()).toBe(SESSION_WATCH);
    await app.time.advance(20_000);
    expect([app.calls.length, app.notices()]).toEqual([before, []]);
  });

  it('leaving the screen cancels the reading of the profile', async () => {
    const app = await open({ [GET]: [hangingReply] });
    const reading = app.calls.find(({ url }) => url.endsWith('/profiles/me'))!;

    app.address.goTo('#/historial');
    await settle();

    expect([reading.init.signal?.aborted, app.time.pendingTasks()]).toEqual([true, SESSION_WATCH]);
  });
});

describe('when someone else saved before', () => {
  const newer = profile({ version: 7, fullName: 'Laura S. R.', phone: '600 000 000', preferredVehicleType: 'BIKE' });

  it('keeps what was written, loads the rest, explains it and saves with the new version', async () => {
    const app = await open({
      [GET]: [json(200, profile()), json(200, newer)],
      [PATCH]: [problem(409, 'concurrent-update'), json(200, profile({ version: 8 }))],
    });
    app.fill({ [PHONE]: '611 111 111' });

    await app.press('Guardar');

    expect(app.alert()).toContain('Se ha guardado otro cambio en tu perfil');
    expect(app.alert()).toContain(CORRELATION_ID);
    expect([app.control(PHONE).value, app.control(NAME).value]).toEqual(['611 111 111', 'Laura S. R.']);
    expect(app.control<HTMLSelectElement>('Vehículo preferido').value).toBe('BIKE');
    expect(updatesOf(app)).toHaveLength(1);
    await app.press('Guardar');

    expect(updatesOf(app)[1]).toEqual({ phone: '611 111 111', version: 7 });
    expect(app.alert()).toBe('');
  });
});

describe('when the save gets no answer', () => {
  it('is a success if the changes are there', async () => {
    const app = await open({ [GET]: [json(200, profile()), json(200, profile({ fullName: 'Ana', version: 3 }))], [PATCH]: [hangingReply] });
    app.fill({ [NAME]: 'Ana' });
    await app.press('Guardar');

    await app.time.advance(3000);

    expect(app.notices()[0]).toContain('Perfil guardado.');
    expect(updatesOf(app)).toHaveLength(1);
  });

  it.each<[string, Reply, number]>([
    ['nothing arrives', hangingReply, 3000],
    ['the proxy answers instead of the service', problem(503, 'dependency-unavailable'), 0],
  ])('otherwise says that it does not know, keeps what was written and lets the user try again: %s', async (_name, reply, wait) => {
    const app = await open({ [PATCH]: [reply, json(200, profile({ fullName: 'Ana', version: 3 }))] });
    app.fill({ [NAME]: 'Ana' });
    await app.press('Guardar');
    await app.time.advance(wait);

    expect(app.alert()).toContain('No sabemos si tus cambios se han guardado');
    expect(app.alert()).toContain(CORRELATION_ID);
    expect(app.control(NAME).value).toBe('Ana');
    await app.press('Guardar');

    expect(updatesOf(app)).toEqual([{ fullName: 'Ana', version: 2 }, { fullName: 'Ana', version: 2 }]);
    expect([app.alert(), app.notices()[0]]).toEqual(['', expect.stringContaining('Perfil guardado.')]);
  });

  /** profiles como es: comprueba la versión, la sube con cada cambio y puede aplicar tarde lo que no llegó a contestar. */
  const service = () => {
    let stored = profile();
    const unanswered: Call[] = [];
    const read = () => json(200, stored);
    const change = (changes: ProfileChanges) => {
      stored = { ...stored, ...changes, version: stored.version + 1 };
    };
    const apply = ({ init }: Call) => {
      const { version, ...changes } = JSON.parse(String(init.body)) as ProfileUpdate;
      if (version !== stored.version) {
        return problem(409, 'concurrent-update');
      }
      change(changes);
      return read();
    };
    const hang = (call: Call) => {
      unanswered.push(call);
      return hangingReply(call);
    };
    const backend = { [GET]: Array.from({ length: 6 }, () => read), [PATCH]: [hang, apply, apply] };
    return { backend, change, applyLate: () => unanswered.forEach(apply), stored: () => stored };
  };
  const ZONE = 'Zona habitual';
  const saveInDoubt = async (backend: Backend, meanwhile: () => void = () => undefined) => {
    const app = await open(backend);
    app.fill({ [ZONE]: 'vegueta' });
    await app.press('Guardar');
    meanwhile();
    await app.time.advance(3000);
    return app;
  };

  it('what the user goes back to is what ends up saved, even if the service applies the change late', async () => {
    const { backend, applyLate, stored } = service();
    const app = await saveInDoubt(backend);

    applyLate();
    expect(stored().homeZoneId).toBe('vegueta');
    app.fill({ [ZONE]: 'tafira' });
    await app.press('Guardar');

    expect([stored().homeZoneId, stored().version]).toEqual(['tafira', 4]);
    expect(app.notices()[0]).toContain('Perfil guardado.');
  });

  it('and also if it tries to apply it after the user has gone back', async () => {
    const { backend, applyLate, stored } = service();
    const app = await saveInDoubt(backend);

    app.fill({ [ZONE]: 'tafira' });
    await app.press('Guardar');
    applyLate();

    expect(stored().homeZoneId).toBe('tafira');
  });

  it('saving again does not overwrite without a word what another device has saved in the same field', async () => {
    const { backend, change, stored } = service();
    const app = await saveInDoubt(backend);
    change({ homeZoneId: 'las-canteras' });

    await app.press('Guardar');
    expect(app.alert()).toContain('Se ha guardado otro cambio en tu perfil');
    expect([stored().homeZoneId, app.control<HTMLSelectElement>(ZONE).value]).toEqual(['las-canteras', 'vegueta']);
    await app.press('Guardar');

    expect(stored().homeZoneId).toBe('vegueta');
  });

  it('nor in one written during the doubt', async () => {
    const { backend, change, stored } = service();
    const app = await saveInDoubt(backend);
    change({ phone: '600 000 000' });
    app.fill({ [PHONE]: '611 111 111' });

    await app.press('Guardar');

    expect(app.alert()).toContain('Se ha guardado otro cambio en tu perfil');
    expect([stored().phone, app.control(PHONE).value]).toEqual(['600 000 000', '611 111 111']);
  });

  it('nor if it was saved before the check, and then there is no doubt', async () => {
    const { backend, change, stored } = service();
    const app = await saveInDoubt(backend, () => change({ homeZoneId: 'las-canteras' }));

    expect(app.alert()).toContain('Se ha guardado otro cambio en tu perfil');
    expect(app.alert()).toContain(CORRELATION_ID);
    expect(app.alert()).not.toContain('No sabemos');
    expect(stored().homeZoneId).toBe('las-canteras');
  });
});

describe('a profile that is not there yet', () => {
  const status = ({ main }: App) => main().querySelector('[role="status"]')?.textContent;

  it('says that it is being prepared and shows it when it arrives', async () => {
    const app = await open({ [GET]: notYet(2) });
    expect(status(app)).toContain('Preparando tu perfil');
    expect(app.buttons()).toEqual([]);

    await app.time.advance(3000);

    expect(status(app)).toBe('Tu perfil ya está listo.');
    expect(app.control(NAME).value).toBe('Laura Santana');
  });

  it('after a while offers to try again or to finish a closure', async () => {
    const app = await open({ [GET]: notYet(6) });

    await app.time.advance(15_000);
    expect(status(app)).toContain('Tu perfil todavía no aparece');
    expect(app.buttons()).toEqual(['Volver a intentarlo', 'Terminar la baja']);
    await app.press('Volver a intentarlo');

    expect(app.control(NAME).value).toBe('Laura Santana');
    expect(app.main().contains(document.activeElement)).toBe(true);
  });

  it('finishing the closure from there asks first, and does not need the profile', async () => {
    const app = await open({ [GET]: notYet(6) });
    await app.time.advance(15_000);

    await app.press('Terminar la baja');
    expect(app.operations().filter((operation) => operation.startsWith('DELETE'))).toEqual([]);
    await app.press('Sí, dar de baja mi cuenta');

    expect(app.operations().filter((operation) => operation.startsWith('DELETE'))).toEqual(['DELETE /profiles/me', 'DELETE /auth/me']);
    expect(app.address.read()).toBe('#/entrar');
  });

  it('leaving the screen stops the wait', async () => {
    const app = await open({ [GET]: notYet(6) });
    app.address.goTo('#/historial');
    await settle();
    const before = app.operations().length;

    await app.time.advance(20_000);

    expect(app.operations()).toHaveLength(before);
  });

  it('announces the wait only once', async () => {
    const announced: string[] = [];
    const app = await open({ [GET]: notYet(6) });
    const region = app.main().querySelector('[role="status"]')!;
    new MutationObserver(() => announced.push(region.textContent ?? '')).observe(region, { childList: true });

    await app.time.advance(15_000);

    expect(announced).toEqual([expect.stringContaining('Tu perfil todavía no aparece')]);
  });

  it('does not go on saying that it is being prepared once it has failed', async () => {
    const app = await open({ [GET]: [...notYet(1), problem(403, 'forbidden')] });

    await app.time.advance(1000);

    expect(status(app)).toBe('');
    expect(app.main().textContent).toContain('No tienes permiso');
  });

  it('another failure is explained and can be retried', async () => {
    const app = await open({ [GET]: [problem(403, 'forbidden')] });
    expect(status(app)).toBe('');
    expect(app.main().textContent).toContain('No tienes permiso');

    await app.press('Reintentar');

    expect(app.control(NAME).value).toBe('Laura Santana');
  });
});
