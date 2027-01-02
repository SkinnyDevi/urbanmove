/** La feature de la cuenta en la app real: de registrarse a darse de baja, y lo que la guarda no deja saltarse. */
import { afterEach, describe, expect, it } from 'vitest';
import { json, problem, settle } from '../doubles';
import { account, jwt, loginResult } from '../fixtures';
import { start } from '../interfaces/account/harness';

afterEach(() => document.body.replaceChildren());

const LOGIN = 'POST /auth/login';

describe('account feature', () => {
  it('a person signs up, waits for the profile, and closes the account', async () => {
    const app = await start({
      at: '#/registro',
      backend: {
        'POST /auth/register': [json(201, account())],
        [LOGIN]: [json(200, loginResult())],
        'GET /profiles/me': [problem(404, 'not-found')],
      },
    });

    app.fill({ 'Nombre completo': 'Laura Santana', Correo: 'laura@example.com', Contraseña: 'secret-password' });
    await app.press('Crear cuenta');
    expect(app.address.read()).toBe('#/');
    app.address.goTo('#/perfil');
    await settle();
    expect(app.main().textContent).toContain('Preparando tu perfil');
    await app.time.advance(1000);
    await app.press('Darme de baja');
    await app.press('Sí, dar de baja mi cuenta');

    expect(app.address.read()).toBe('#/entrar');
    expect(app.notices()[0]).toContain('Tu cuenta se ha dado de baja.');
    await app.time.advance(5000);
    expect(app.time.pendingTasks()).toBe(0);
  });

  it('after logging in, goes back to the screen that was asked for', async () => {
    const app = await start({ at: '#/perfil', backend: { [LOGIN]: [json(200, loginResult())] } });
    expect(app.title()).toBe('Entrar');

    app.fill({ Correo: 'laura@example.com', Contraseña: 'secret-password' });
    await app.press('Entrar');

    expect(app.title()).toBe('Perfil');
  });

  it('a pending closure is also resumed when logging in again', async () => {
    const app = await start({ at: '#/entrar', marked: true, backend: { [LOGIN]: [json(200, loginResult())] } });

    app.fill({ Correo: 'laura@example.com', Contraseña: 'secret-password' });
    await app.press('Entrar');

    expect(app.address.read()).toBe('#/perfil');
    expect(app.main().textContent).toContain('Termina la baja de tu cuenta');
  });

  it('a pending closure does not let anyone reserve another vehicle', async () => {
    const app = await start({ at: '#/vehiculos', marked: true, saved: jwt() });

    expect(app.address.read()).toBe('#/perfil');
  });

  it('the pending closure of one person does not affect another', async () => {
    const app = await start({ at: '#/historial', marked: true, saved: jwt({ sub: 'usr-0008' }) });

    expect(app.address.read()).toBe('#/historial');
  });

  it('a 401 in the profile closes the session, with a single notice', async () => {
    const app = await start({ at: '#/perfil', saved: jwt(), backend: { 'GET /profiles/me': [problem(401, 'unauthorized')] } });

    expect([app.title(), app.core.session.current()]).toEqual(['Entrar', null]);
    expect(app.notices()).toHaveLength(1);
  });
});
