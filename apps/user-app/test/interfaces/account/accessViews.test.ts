/** Entrar y registrarse: lo que se ve, se valida, se envía y se anuncia. */
import { afterEach, describe, expect, it, vi } from 'vitest';
import { hangingReply, headersOf, json, problem, settle } from '../../doubles';
import { account, CORRELATION_ID, jwt, loginResult } from '../../fixtures';
import { operationOf, start, type Backend } from './harness';

const PASSWORD = 'secret-password';
const LOGIN = 'POST /auth/login';
const REGISTER = 'POST /auth/register';

const loggedIn = () => json(200, loginResult());
const registered = () => json(201, account());

afterEach(() => document.body.replaceChildren());

describe('log in', () => {
  const open = async (backend: Backend = {}) => {
    const app = await start({ at: '#/entrar', backend });
    app.fill({ Correo: 'laura@example.com', Contraseña: PASSWORD });
    return app;
  };

  it('sends the email without the spaces around it and the password as written, and lets the router go on', async () => {
    const { fill, press, calls, address, core } = await open({ [LOGIN]: [loggedIn()] });
    fill({ Correo: '  laura@example.com ', Contraseña: ` ${PASSWORD} ` });

    await press('Entrar');

    expect(JSON.parse(String(calls[0].init.body))).toEqual({ email: 'laura@example.com', password: ` ${PASSWORD} ` });
    expect(headersOf(calls[0])).not.toHaveProperty('Authorization');
    expect(headersOf(calls[0])).not.toHaveProperty('Idempotency-Key');
    expect(address.read()).toBe('#/');
    expect(core.session.token()).toBe(jwt());
  });

  it('shows wrong credentials in the form, with the focus in the password and what was written', async () => {
    const { press, alert, control, notices, address } = await open({ [LOGIN]: [problem(401, 'invalid-credentials')] });

    await press('Entrar');

    expect(alert()).toContain('El correo o la contraseña no son correctos.');
    expect(alert()).toContain(CORRELATION_ID);
    expect(notices()).toEqual([]);
    expect(document.activeElement).toBe(control('Contraseña'));
    expect(control('Correo').value).toBe('laura@example.com');
    expect(address.read()).toBe('#/entrar');
  });

  it('shows in the form that the account is not for this app, with the focus in the email', async () => {
    const accessToken = jwt({ roles: ['maintenance'] });
    const { press, alert, control, core } = await open({ [LOGIN]: [json(200, loginResult({ accessToken }))] });

    await press('Entrar');

    expect(alert()).toBe('Esta cuenta no puede usar la app de usuario.');
    expect(document.activeElement).toBe(control('Correo'));
    expect(core.session.current()).toBeNull();
  });

  it('a new attempt takes away the previous message, without moving the page', async () => {
    const { press, alert, broughtIntoView } = await open({ [LOGIN]: [problem(401, 'invalid-credentials'), hangingReply] });
    await press('Entrar');
    expect(broughtIntoView).toEqual([[alert(), { block: 'nearest' }]]);

    await press('Entrar');

    expect(alert()).toBe('');
    expect(broughtIntoView).toHaveLength(1);
  });

  it('asks for both fields before sending anything', async () => {
    const { press, fill, errorOf, calls, control } = await open();
    fill({ Correo: 'laura', Contraseña: '' });

    await press('Entrar');

    expect(errorOf('Correo')).toContain('correo válido');
    expect(errorOf('Contraseña')).toBe('Escribe tu contraseña');
    expect(document.activeElement).toBe(control('Correo'));
    expect(calls).toEqual([]);
  });

  it('a service that is down is a notice, and the form can be sent again', async () => {
    const down = () => problem(503, 'dependency-unavailable');
    const { press, notices, time, address, button } = await open({ [LOGIN]: [down(), down(), down(), loggedIn()] });

    await press('Entrar');
    await time.advance(5000);
    expect(notices()[0]).toContain('El servicio no responde');
    expect(document.activeElement).toBe(button('Entrar'));
    await press('Entrar');

    expect(address.read()).toBe('#/');
  });

  it('a double click sends it once', async () => {
    const { button, calls } = await open({ [LOGIN]: [hangingReply] });

    button('Entrar').click();
    button('Entrar').click();
    await settle();

    expect(calls).toHaveLength(1);
  });

  it('leaving the screen cancels it and leaves nothing running', async () => {
    const { press, calls, address, time, title, notices } = await open({ [LOGIN]: [hangingReply] });
    await press('Entrar');

    address.goTo('#/registro');
    await settle();

    expect(calls[0].init.signal?.aborted).toBe(true);
    expect([title(), time.pendingTasks(), notices()]).toEqual(['Crear cuenta', 0, []]);
  });

  it('lets the browser fill in the saved credentials, and leads to the registration', async () => {
    const { control, main } = await open();

    expect([control('Correo').autocomplete, control('Contraseña').autocomplete]).toEqual(['username', 'current-password']);
    expect(control('Contraseña').type).toBe('password');
    expect(main().querySelector('a')?.getAttribute('href')).toBe('#/registro');
  });
});

describe('register', () => {
  const open = async (backend: Backend = {}) => {
    const app = await start({ at: '#/registro', backend });
    app.fill({ 'Nombre completo': ' Laura Santana ', Correo: ' laura@example.com ', Contraseña: ` ${PASSWORD} ` });
    return app;
  };

  it('creates the account, logs in and goes on; the password is sent as written', async () => {
    const { press, calls, address } = await open({ [REGISTER]: [registered()], [LOGIN]: [loggedIn()] });

    await press('Crear cuenta');

    expect(calls.slice(0, 2).map(operationOf)).toEqual([REGISTER, LOGIN]);
    expect(JSON.parse(String(calls[0].init.body))).toEqual({
      fullName: 'Laura Santana',
      email: 'laura@example.com',
      password: ` ${PASSWORD} `,
    });
    expect(headersOf(calls[0])).toHaveProperty('Idempotency-Key');
    expect(address.read()).toBe('#/');
  });

  it('shows a taken email in its field, with the focus there', async () => {
    const { press, errorOf, control, notices } = await open({ [REGISTER]: [problem(409, 'email-already-registered')] });

    await press('Crear cuenta');

    expect(errorOf('Correo')).toContain('Ya hay una cuenta con ese correo');
    expect(document.activeElement).toBe(control('Correo'));
    expect(notices()).toEqual([]);
  });

  it('if only the login fails, says that the account exists and leads to log in, with no way back to the form', async () => {
    const { press, address, title, notices, operations, time } = await open({
      [REGISTER]: [registered()],
      [LOGIN]: [problem(500, 'internal'), problem(500, 'internal'), problem(500, 'internal')],
    });

    await press('Crear cuenta');
    await time.advance(10_000);

    expect([title(), address.history]).toEqual(['Entrar', ['#/entrar']]);
    expect(notices()[0]).toContain('Tu cuenta ya está creada');
    expect(notices()[1]).toContain(CORRELATION_ID);
    expect(operations().filter((operation) => operation === REGISTER)).toHaveLength(1);
  });

  it('shows all the mistakes together', async () => {
    const { press, fill, errorOf, control, calls } = await open();
    fill({ 'Nombre completo': ' ', Correo: 'laura@', Contraseña: 'corta' });

    await press('Crear cuenta');

    expect(['Nombre completo', 'Correo', 'Contraseña'].map(errorOf)).toEqual([
      'Este dato es obligatorio',
      expect.stringContaining('correo válido'),
      'Debe tener al menos 8 caracteres',
    ]);
    expect(document.activeElement).toBe(control('Nombre completo'));
    expect(calls).toEqual([]);
  });

  it('takes to its field what the service rejects', async () => {
    const errors = [{ field: 'email', message: 'must be a valid email address' }];
    const { press, errorOf } = await open({ [REGISTER]: [problem(400, 'validation', { errors })] });

    await press('Crear cuenta');

    expect(errorOf('Correo')).toContain('El servicio no ha aceptado este dato');
  });

  it('a double click creates a single account', async () => {
    const { button, calls } = await open({ [REGISTER]: [hangingReply] });

    button('Crear cuenta').click();
    button('Crear cuenta').click();
    await settle();

    expect(calls).toHaveLength(1);
  });

  it.each<[string, Backend]>([
    ['the registration', { [REGISTER]: [hangingReply] }],
    ['the login that follows it', { [REGISTER]: [registered()], [LOGIN]: [hangingReply] }],
  ])('leaving the screen cancels %s and leaves nothing running', async (_name, backend) => {
    const { press, calls, address, time, title, notices } = await open(backend);
    await press('Crear cuenta');

    address.goTo('#/entrar');
    await settle();

    expect(calls.at(-1)?.init.signal?.aborted).toBe(true);
    expect([title(), time.pendingTasks(), notices()]).toEqual(['Entrar', 0, []]);
  });

  it('asks the browser for a new password', async () => {
    const { control } = await open();

    expect(['Nombre completo', 'Correo', 'Contraseña'].map((label) => control(label).autocomplete)).toEqual(['name', 'email', 'new-password']);
  });
});

describe('the password', () => {
  it('is not kept, logged or shown anywhere', async () => {
    const logged = (['log', 'info', 'warn', 'error', 'debug'] as const).map((level) => vi.spyOn(console, level));
    const stored = vi.spyOn(Storage.prototype, 'setItem');
    const backend = { [LOGIN]: [problem(401, 'invalid-credentials'), new TypeError('offline'), loggedIn()] };
    const { fill, press, root, time, calls } = await start({ at: '#/entrar', backend });
    fill({ Correo: 'laura@example.com', Contraseña: PASSWORD });

    await press('Entrar');
    expect(root.textContent).not.toContain(PASSWORD);
    await press('Entrar');
    await time.advance(1000);

    expect([...logged, stored].flatMap((spy) => spy.mock.calls).join()).not.toContain(PASSWORD);
    expect(calls.map(({ url }) => url).join()).not.toContain(PASSWORD);
    expect(document.documentElement.outerHTML).not.toContain(PASSWORD);
    vi.restoreAllMocks();
  });
});
