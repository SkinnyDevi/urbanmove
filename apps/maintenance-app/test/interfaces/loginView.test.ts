/** Pantalla de entrada en jsdom: validación nativa, un solo envío, mensajes y foco; al final, la app entera con un fetch falso. */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { LoginResult } from '../../src/application/loginWorkflow';
import type { Credentials } from '../../src/application/ports';
import type { Session } from '../../src/domain/session';
import { loginView } from '../../src/interfaces/ui/loginView';
import { jwt, json, technicianSession } from '../fixtures';

const EMAIL = 'tech@example.com';
const PASSWORD = 'only-for-tests';
const WRONG_CREDENTIALS: LoginResult = { kind: 'refused', reason: 'invalid-credentials' };
const UNAVAILABLE: LoginResult = { kind: 'failed', reason: 'unavailable', correlationId: 'corr-1' };

function screen() {
  return {
    form: document.querySelector('form')!,
    email: document.querySelector<HTMLInputElement>('#login-email')!,
    password: document.querySelector<HTMLInputElement>('#login-password')!,
    button: document.querySelector<HTMLButtonElement>('button[type=submit]')!,
    alert: document.querySelector('[role=alert]')!,
  };
}

function fillIn(email = EMAIL, password = PASSWORD): void {
  screen().email.value = email;
  screen().password.value = password;
}

function render(message?: string) {
  const sent: Credentials[] = [];
  const opened: Session[] = [];
  const answers: Array<(result: LoginResult) => void> = [];
  const workflow = {
    logIn: (credentials: Credentials) => {
      sent.push(credentials);
      return new Promise<LoginResult>((resolve) => answers.push(resolve));
    },
  };
  document.body.replaceChildren(loginView(workflow, (session) => opened.push(session), message));
  const answer = async (result: LoginResult) => {
    answers.shift()!(result);
    await vi.waitFor(() => expect(screen().button.disabled).toBe(false));
  };
  return { ...screen(), sent, opened, answer };
}

describe('login form', () => {
  it.each([
    ['an empty email', '', PASSWORD],
    ['an empty password', EMAIL, ''],
    ['a malformed email', 'tech', PASSWORD],
  ])('native validation stops %s', (_name, email, password) => {
    const { form, button, sent } = render();
    fillIn(email, password);

    button.click();

    expect(form.checkValidity()).toBe(false);
    expect(form.noValidate).toBe(false);
    expect(sent).toEqual([]);
  });

  it('labels the fields and lets a password manager fill them in', () => {
    const { email, password } = render();

    expect(email.labels![0].textContent).toBe('Correo');
    expect(password.labels![0].textContent).toBe('Contraseña');
    expect(email.autocomplete).toBe('username');
    expect(password.autocomplete).toBe('current-password');
    expect(password.type).toBe('password');
  });

  it('would not put the password in the URL if the browser sent the form by itself', () => {
    const { form } = render();
    fillIn();

    expect(form.method).toBe('post');
    expect([...new FormData(form).keys()]).toEqual([]);
  });

  it('does not limit the length of the password, which would cut it silently', () => {
    expect(render().password.hasAttribute('maxlength')).toBe(false);
  });

  it('shows the message it receives', () => {
    expect(render('La sesión ha caducado. Vuelve a entrar.').alert.textContent).toBe('La sesión ha caducado. Vuelve a entrar.');
  });

  it('sends the password exactly as typed and opens the session of a technician', async () => {
    const { button, sent, opened, answer } = render();
    const session = technicianSession();
    fillIn(EMAIL, ' with spaces ');

    button.click();
    await answer({ kind: 'signed-in', session });

    expect(sent).toEqual([{ email: EMAIL, password: ' with spaces ' }]);
    expect(opened).toEqual([session]);
  });
});

describe('while the login is being sent', () => {
  it('sends it only once, whether by a double click or by pressing Enter, and never lets the browser send the form', async () => {
    const { form, button, sent, answer } = render();
    const submits: Event[] = [];
    form.addEventListener('submit', (event) => submits.push(event));
    fillIn();

    button.click();
    expect(button.disabled).toBe(true);
    button.click();
    form.requestSubmit();
    expect(sent).toHaveLength(1);
    expect(submits.map((event) => event.defaultPrevented)).toEqual([true, true]);

    await answer(UNAVAILABLE);
    button.click();
    expect(sent).toHaveLength(2);
  });

  it('clears the previous message', async () => {
    const { button, alert, answer } = render();
    fillIn();
    button.click();
    await answer(UNAVAILABLE);

    button.click();

    expect(alert.textContent).toBe('');
  });
});

describe('when the login does not succeed', () => {
  it.each<[string, LoginResult, string]>([
    ['wrong credentials', WRONG_CREDENTIALS, 'Correo o contraseña incorrectos'],
    ['an account without access', { kind: 'refused', reason: 'no-access' }, 'Esta cuenta no tiene acceso a mantenimiento'],
    ['an invalid request', { kind: 'failed', reason: 'invalid-request', correlationId: 'corr-1' },
      'Revisa el correo y la contraseñacorrelationId: corr-1'],
    ['a service failure', UNAVAILABLE, 'No se ha podido entrar. Vuelve a intentarlocorrelationId: corr-1'],
    ['a response without a token', { kind: 'failed', reason: 'unavailable' }, 'No se ha podido entrar. Vuelve a intentarlo'],
  ])('explains %s inside the form and keeps the email', async (_name, result, text) => {
    const { form, email, button, alert, opened, answer } = render();
    fillIn();

    button.click();
    await answer(result);

    expect(form.contains(alert)).toBe(true);
    expect(alert.textContent).toBe(text);
    expect(email.value).toBe(EMAIL);
    expect(opened).toEqual([]);
  });

  it('wrong credentials move the focus to the password', async () => {
    const { button, password, answer } = render();
    fillIn();
    button.focus();

    button.click();
    await answer(WRONG_CREDENTIALS);

    expect(document.activeElement).toBe(password);
  });

  it('gives the focus back to the button when disabling it took it away', async () => {
    const { button, email, answer } = render();
    fillIn();
    button.focus();

    button.click();
    // Un navegador quita el foco al botón desactivado; jsdom no, así que se le quita pasando por otro campo.
    email.focus();
    email.blur();
    expect(document.activeElement).toBe(document.body);
    await answer(UNAVAILABLE);

    expect(document.activeElement).toBe(button);
  });

  it('does not take the focus from the field the person moved to meanwhile', async () => {
    const { button, email, answer } = render();
    fillIn();
    button.focus();

    button.click();
    email.focus();
    await answer(UNAVAILABLE);

    expect(document.activeElement).toBe(email);
  });
});

describe('the whole app', () => {
  interface SentRequest {
    url: string;
    headers: Record<string, string>;
  }

  const HOUR_MS = 3_600_000;
  const LOGIN_URL = '/api/identity/auth/login';
  const tokenOf = (sub: string, role = 'maintenance') => jwt({ sub, roles: [role], exp: Math.floor(Date.now() / 1000) + 3600 });
  const saveSession = (token = tokenOf('usr-0002')) => sessionStorage.setItem('urbanmove.maintenance.token', token);
  const technician = () => document.querySelector('.who')?.textContent;
  let requests: SentRequest[];
  let logs: unknown[][];

  /** Arranca main.ts; `respond` contesta a cada petición. */
  async function startApp(respond: (request: SentRequest) => Response | Promise<Response>): Promise<void> {
    vi.stubGlobal('fetch', async (url: string, init: RequestInit) => {
      const request = { url, headers: init.headers as Record<string, string> };
      requests.push(request);
      return respond(request);
    });
    await import('../../src/main');
  }

  function logIn(): void {
    fillIn();
    screen().button.click();
  }

  function logOut(): void {
    document.querySelector<HTMLButtonElement>('.topbar button')!.click();
  }

  beforeEach(() => {
    requests = [];
    logs = [];
    for (const method of ['log', 'info', 'warn', 'error', 'debug'] as const) {
      vi.spyOn(console, method).mockImplementation((...args) => void logs.push(args));
    }
    sessionStorage.clear();
    const root = document.createElement('div');
    root.id = 'app';
    document.body.replaceChildren(root);
    vi.resetModules();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('logs in without a token, uses the new one afterwards and never keeps the password', async () => {
    const token = tokenOf('usr-0002');
    // Uno falso, porque el localStorage de los tests cambia con la versión de Node y puede no existir.
    const localStorage = { setItem: vi.fn() };
    vi.stubGlobal('localStorage', localStorage);
    await startApp(({ url }) => json(200, url === LOGIN_URL ? { accessToken: token } : { items: [] }));

    logIn();
    await vi.waitFor(() => expect(technician()).toBe('usr-0002'));

    expect(requests[0].headers).not.toHaveProperty('Authorization');
    expect(requests[0].headers).not.toHaveProperty('Idempotency-Key');
    expect(requests[1].headers.Authorization).toBe(`Bearer ${token}`);
    expect(Object.values(sessionStorage)).toEqual([token]);
    expect(localStorage.setItem).not.toHaveBeenCalled();
    expect(JSON.stringify([requests, logs, location.href])).not.toContain(PASSWORD);
  });

  it('does not save the token of an account without the maintenance role', async () => {
    await startApp(() => json(200, { accessToken: tokenOf('usr-1', 'admin') }));

    logIn();
    await vi.waitFor(() => expect(screen().alert.textContent).toBe('Esta cuenta no tiene acceso a mantenimiento'));

    expect(sessionStorage).toHaveLength(0);
  });

  it('does not show what the service says about a 400', async () => {
    const problem = { type: '/problems/validation-error', title: 'Bad request', detail: `email ${EMAIL} is invalid`, correlationId: 'corr-7' };
    await startApp(() => json(400, problem, 'application/problem+json'));

    logIn();
    await vi.waitFor(() => expect(screen().alert.textContent).toBe('Revisa el correo y la contraseñacorrelationId: corr-7'));
  });

  it('a 401 from any other service goes back to the login and says why', async () => {
    saveSession();

    await startApp(() => json(401, { type: '/problems/unauthorized' }));
    await vi.waitFor(() => expect(screen().alert?.textContent).toBe('La sesión ha caducado. Vuelve a entrar.'));

    expect(sessionStorage).toHaveLength(0);
  });

  it('a late 401 of the previous session does not close the new one', async () => {
    const previous = tokenOf('usr-0001');
    const current = tokenOf('usr-0002');
    const ofPrevious = (request: SentRequest) => request.headers.Authorization === `Bearer ${previous}`;
    let answerPrevious = (): void => undefined;
    const late = new Promise<void>((resolve) => { answerPrevious = resolve; });
    saveSession(previous);
    await startApp((request) => {
      if (ofPrevious(request)) {
        return late.then(() => json(401, { type: '/problems/unauthorized' }));
      }
      return json(200, request.url === LOGIN_URL ? { accessToken: current } : { items: [] });
    });
    logOut();
    logIn();
    await vi.waitFor(() => expect(technician()).toBe('usr-0002'));
    expect(requests.filter(ofPrevious)).toHaveLength(1);

    answerPrevious();
    // La vista anterior pide las órdenes cuando ya ha tratado el 401 de las zonas: esa segunda petición prueba que se procesó.
    await vi.waitFor(() => expect(requests.filter(ofPrevious)).toHaveLength(2));

    expect(technician()).toBe('usr-0002');
    expect(Object.values(sessionStorage)).toEqual([current]);
  });

  it('goes back to the login when the token expires', async () => {
    vi.useFakeTimers();
    saveSession();
    await startApp(() => json(200, { items: [] }));
    expect(technician()).toBe('usr-0002');

    await vi.advanceTimersByTimeAsync(HOUR_MS);

    expect(screen().alert.textContent).toBe('La sesión ha caducado. Vuelve a entrar.');
  });

  it('leaves no timer running after "Salir"', async () => {
    vi.useFakeTimers();
    saveSession();
    await startApp(() => json(200, { items: [] }));
    await vi.advanceTimersByTimeAsync(0);
    expect(vi.getTimerCount()).toBe(1);

    logOut();
    // jsdom avisa de cada cambio en sessionStorage con un setTimeout de 0 ms: se deja pasar para contar solo los de la app.
    await vi.advanceTimersByTimeAsync(0);

    expect(screen().alert.textContent).toBe('');
    expect(vi.getTimerCount()).toBe(0);
  });
});
