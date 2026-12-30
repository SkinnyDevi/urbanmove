/** Adaptadores HTTP de la cuenta y el perfil: identity y profiles detrás del proxy /api/<servicio>. */
import type {
  AccountCloser,
  AdminDirectory,
  Authenticator,
  ProfileEditor,
  ProfileEraser,
  ProfileReader,
  Registrar,
} from '../application/ports/accountPorts';
import type { RequestOptions } from '../application/ports/devicePorts';
import type { Credentials, LoginResult, Registration, UserAccount } from '../domain/account';
import type { Page } from '../domain/fleet';
import type { Profile, ProfileUpdate } from '../domain/profile';
import type { HttpClient } from './httpClient';

const PAGE_SIZE = 20;
const IDENTITY = '/api/identity';
const MY_PROFILE = '/api/profiles/profiles/me';

export class HttpAccounts implements Authenticator, Registrar, AccountCloser, AdminDirectory {
  constructor(private readonly http: HttpClient) {}

  logIn(credentials: Credentials, { signal }: RequestOptions = {}): Promise<LoginResult> {
    return this.http.send({ method: 'POST', path: `${IDENTITY}/auth/login`, body: credentials, anonymous: true, signal });
  }

  register(registration: Registration, idempotencyKey: string, { signal }: RequestOptions = {}): Promise<UserAccount> {
    return this.http.send({
      method: 'POST',
      path: `${IDENTITY}/auth/register`,
      body: registration,
      idempotencyKey,
      anonymous: true,
      signal,
    });
  }

  closeMine({ signal }: RequestOptions = {}): Promise<void> {
    return this.http.send({ method: 'DELETE', path: `${IDENTITY}/auth/me`, signal });
  }

  activeAdmins(cursor?: string, { signal }: RequestOptions = {}): Promise<Page<UserAccount>> {
    const query = { role: 'admin', status: 'ACTIVE', limit: PAGE_SIZE, cursor };
    return this.http.send({ method: 'GET', path: `${IDENTITY}/users`, query, signal });
  }
}

export class HttpProfiles implements ProfileReader, ProfileEditor, ProfileEraser {
  constructor(private readonly http: HttpClient) {}

  mine({ signal }: RequestOptions = {}): Promise<Profile> {
    return this.http.send({ method: 'GET', path: MY_PROFILE, signal });
  }

  update(update: ProfileUpdate, { signal }: RequestOptions = {}): Promise<Profile> {
    return this.http.send({ method: 'PATCH', path: MY_PROFILE, body: update, signal });
  }

  eraseMine({ signal }: RequestOptions = {}): Promise<void> {
    return this.http.send({ method: 'DELETE', path: MY_PROFILE, signal });
  }
}
