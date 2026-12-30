/** Lo que envían de verdad los adaptadores de la cuenta cumple los contratos de identity y profiles. */
import { describe, expect, it } from 'vitest';
import type { ProfileUpdate } from '../../src/domain/profile';
import { HttpAccounts, HttpProfiles } from '../../src/infrastructure/accountApis';
import { httpClient, json, noContent } from '../doubles';
import { account, loginResult, page, problemBody, profile } from '../fixtures';
import { expectRequest, expectResponse } from './openapi';

const KEY = '3b241101-e2bb-4255-8caf-4136c566a962';
const CREDENTIALS = { email: 'laura@example.com', password: 'StrongPassword2026!' };

type Operation = [service: string, operationId: string, status: number];

/** Ejecuta el adaptador contra una respuesta válida y comprueba la petición; devuelve lo que entiende y lo que envió. */
async function exchange<T>(
  use: (apis: { accounts: HttpAccounts; profiles: HttpProfiles }) => Promise<T>,
  [service, operationId, status]: Operation,
  body?: unknown,
) {
  expectResponse(service, operationId, status, body);
  const { http, calls } = httpClient([body === undefined ? noContent() : json(status, body)]);
  const result = await use({ accounts: new HttpAccounts(http), profiles: new HttpProfiles(http) });
  expect(calls).toHaveLength(1);
  expectRequest(calls[0], operationId);
  return { result, call: calls[0] };
}

describe('identity', () => {
  it('logs in without the token', async () => {
    const { result } = await exchange(({ accounts }) => accounts.logIn(CREDENTIALS), ['identity', 'loginUser', 200], loginResult());

    expect(result).toEqual(loginResult());
  });

  it.each([201, 200])('registers an account, new or repeated (%i)', async (status) => {
    const { result, call } = await exchange(
      ({ accounts }) => accounts.register({ ...CREDENTIALS, fullName: 'Laura Santana' }, KEY),
      ['identity', 'registerUser', status],
      account(),
    );

    expect(result).toEqual(account());
    expect(call.init.headers).toMatchObject({ 'Idempotency-Key': KEY });
  });

  it('closes the own account', async () => {
    const { result } = await exchange(({ accounts }) => accounts.closeMine(), ['identity', 'deleteCurrentUser', 204]);

    expect(result).toBeUndefined();
  });

  it('lists the active admins page by page', async () => {
    const body = page([account({ roles: ['user', 'admin'] })], 'next');
    const { result, call } = await exchange(({ accounts }) => accounts.activeAdmins('abc'), ['identity', 'listUsers', 200], body);

    expect(result).toEqual(body);
    expect(call.url).toBe('/api/identity/users?role=admin&status=ACTIVE&limit=20&cursor=abc');
  });
});

describe('profiles', () => {
  it('reads the own profile', async () => {
    const { result } = await exchange(({ profiles }) => profiles.mine(), ['profiles', 'getMyProfile', 200], profile());

    expect(result).toEqual(profile());
  });

  it.each<ProfileUpdate>([
    { version: 2, fullName: 'Laura S.', phone: '+34 600 000 000', preferredVehicleType: 'BIKE', homeZoneId: 'tafira', notificationsEnabled: false },
    { version: 2, phone: null, preferredVehicleType: null, homeZoneId: null },
  ])('updates it with %j', async (update) => {
    const { call } = await exchange(({ profiles }) => profiles.update(update), ['profiles', 'updateMyProfile', 200], profile({ version: 3 }));

    expect(JSON.parse(String(call.init.body))).toEqual(update);
  });

  it('erases it', async () => {
    const { result } = await exchange(({ profiles }) => profiles.eraseMine(), ['profiles', 'deleteMyProfile', 204]);

    expect(result).toBeUndefined();
  });
});

describe('problems the account screens tell apart', () => {
  it.each<[...Operation, slug: string, extra?: Record<string, unknown>]>([
    ['identity', 'loginUser', 401, 'invalid-credentials'],
    ['identity', 'registerUser', 409, 'email-already-registered'],
    ['identity', 'deleteCurrentUser', 409, 'last-admin'],
    ['profiles', 'getMyProfile', 404, 'not-found'],
    ['profiles', 'updateMyProfile', 409, 'concurrent-update'],
    ['profiles', 'updateMyProfile', 503, 'dependency-unavailable'],
    ['profiles', 'updateMyProfile', 400, 'validation', { errors: [{ field: 'homeZoneId', message: "Zone 'x' does not exist" }] }],
  ])('%s %s %i %s', (service, operationId, status, slug, extra) => {
    expectResponse(service, operationId, status, problemBody(status, slug, extra));
  });
});
