/** Entrar y registrarse con servicios falsos: qué se considera una negativa, qué un fallo y qué queda hecho. */
import { describe, expect, it } from 'vitest';
import { AccessWorkflow } from '../../src/application/accessWorkflow';
import { ApiError, CancelledError } from '../../src/application/apiError';
import { IdempotentActions } from '../../src/application/idempotentActions';
import type { RequestOptions } from '../../src/application/ports/devicePorts';
import { SessionManager } from '../../src/application/sessionManager';
import type { Problem } from '../../src/application/problem';
import { InvalidSessionError } from '../../src/domain/session';
import { ManualTime, sequence } from '../doubles';
import { account, jwt, loginResult, USER_ID } from '../fixtures';

const REGISTRATION = { fullName: 'Laura Santana', email: 'laura@example.com', password: 'secret-password' };
const CREDENTIALS = { email: REGISTRATION.email, password: REGISTRATION.password };

const failure = (status: number, kind: Exclude<Problem['kind'], 'validation'>) =>
  new ApiError({ status, problem: { kind }, correlationId: 'c' });

/** Los errores de cada lista se lanzan por orden; cuando se acaban, todo va bien. */
function setUp({ registers = [], logins = [], token = jwt() }: { registers?: Error[]; logins?: Error[]; token?: string } = {}) {
  const time = new ManualTime();
  const saved: string[] = [];
  const tokens = { load: () => null, save: (value: string) => void saved.push(value), clear: () => undefined };
  const session = new SessionManager({ tokens, clock: time, scheduler: time });
  const sent: Array<{ what: string; data: unknown; key?: string; signal?: AbortSignal }> = [];
  const answer = <T>(errors: Error[], value: T): T => {
    const error = errors.shift();
    if (error) {
      throw error;
    }
    return value;
  };
  const accounts = {
    logIn: async (data: unknown, { signal }: RequestOptions = {}) => {
      sent.push({ what: 'login', data, signal });
      return answer(logins, loginResult({ accessToken: token }));
    },
    register: async (data: unknown, key: string, { signal }: RequestOptions = {}) => {
      sent.push({ what: 'register', data, key, signal });
      return answer(registers, account());
    },
  };
  const access = new AccessWorkflow({ accounts, actions: new IdempotentActions(sequence()), session });
  return { access, session, sent, saved, steps: () => sent.map(({ what }) => what) };
}

describe('logging in', () => {
  it('opens the session with the token', async () => {
    const { access, session, sent, saved } = setUp();
    const { signal } = new AbortController();

    expect(await access.logIn(CREDENTIALS, { signal })).toEqual({ kind: 'signed-in' });

    expect(session.current()?.userId).toBe(USER_ID);
    expect(sent).toEqual([{ what: 'login', data: CREDENTIALS, signal }]);
    expect(saved).toEqual([jwt()]);
  });

  it('wrong credentials are a refusal and leave the session as it was', async () => {
    const reason = failure(401, 'invalid-credentials');
    const { access, session } = setUp({ logins: [reason] });

    expect(await access.logIn(CREDENTIALS)).toEqual({ kind: 'refused', reason });
    expect(session.current()).toBeNull();
  });

  it('an account without the user role is refused too, and its token is not kept', async () => {
    const { access, session, saved } = setUp({ token: jwt({ roles: ['maintenance'] }) });

    const result = await access.logIn(CREDENTIALS);

    expect(result).toMatchObject({ kind: 'refused', reason: { message: 'Esta cuenta no puede usar la app de usuario.' } });
    expect(result).toHaveProperty('reason', expect.any(InvalidSessionError));
    expect([session.current(), saved]).toEqual([null, []]);
  });

  it.each([failure(0, 'network'), failure(401, 'unauthorized'), new CancelledError(), new TypeError('bug')])(
    'anything else is a failure (%s)',
    async (error) => {
      await expect(setUp({ logins: [error] }).access.logIn(CREDENTIALS)).rejects.toBe(error);
    },
  );
});

describe('signing up', () => {
  it('creates the account, with its idempotency key, and then logs in', async () => {
    const { access, session, sent } = setUp();
    const { signal } = new AbortController();

    expect(await access.signUp(REGISTRATION, { signal })).toEqual({ kind: 'signed-in' });

    expect(sent).toEqual([
      { what: 'register', data: REGISTRATION, key: 'key-1', signal },
      { what: 'login', data: CREDENTIALS, signal },
    ]);
    expect(session.current()?.userId).toBe(USER_ID);
  });

  it('a taken email is told apart and does not log in', async () => {
    const reason = failure(409, 'email-already-registered');
    const { access, steps } = setUp({ registers: [reason] });

    expect(await access.signUp(REGISTRATION)).toEqual({ kind: 'email-taken', reason });
    expect(steps()).toEqual(['register']);
  });

  it('repeating it after a doubtful failure uses the same key, so that there are not two accounts', async () => {
    const { access, sent } = setUp({ registers: [failure(0, 'network')] });

    await expect(access.signUp(REGISTRATION)).rejects.toMatchObject({ status: 0 });
    await access.signUp(REGISTRATION);

    expect(sent.filter(({ what }) => what === 'register').map(({ key }) => key)).toEqual(['key-1', 'key-1']);
  });

  it('with other data it is another registration, with its own key', async () => {
    const { access, sent } = setUp({ registers: [failure(0, 'network')] });
    const corrected = { ...REGISTRATION, email: 'laura.santana@example.com' };

    await expect(access.signUp(REGISTRATION)).rejects.toMatchObject({ status: 0 });
    await access.signUp(corrected);

    expect(sent.filter(({ what }) => what === 'register').map(({ key }) => key)).toEqual(['key-1', 'key-2']);
  });

  it('a double click registers and logs in with a single registration', async () => {
    const { access, steps } = setUp();

    await Promise.all([access.signUp(REGISTRATION), access.signUp(REGISTRATION)]);

    expect(steps().filter((step) => step === 'register')).toHaveLength(1);
  });

  it.each([failure(0, 'network'), failure(401, 'invalid-credentials'), new InvalidSessionError('no')])(
    'if only the login fails, says that the account exists (%s)',
    async (reason) => {
      const { access, session } = setUp({ logins: [reason] });

      expect(await access.signUp(REGISTRATION)).toEqual({ kind: 'account-only', reason });
      expect(session.current()).toBeNull();
    },
  );

  it('leaving the screen during the login is not a result to show', async () => {
    await expect(setUp({ logins: [new CancelledError()] }).access.signUp(REGISTRATION)).rejects.toThrow(CancelledError);
  });
});
