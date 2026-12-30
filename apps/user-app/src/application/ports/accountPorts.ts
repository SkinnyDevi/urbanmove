/** Puertos de la cuenta y el perfil: lo que la app necesita de identity y profiles. */
import type { Credentials, LoginResult, Registration, UserAccount } from '../../domain/account';
import type { Page } from '../../domain/fleet';
import type { Profile, ProfileUpdate } from '../../domain/profile';
import type { RequestOptions } from './devicePorts';

export interface Authenticator {
  /** Credenciales erróneas: ApiError con problem.kind `invalid-credentials`, que no cierra la sesión. */
  logIn(credentials: Credentials, options?: RequestOptions): Promise<LoginResult>;
}

export interface Registrar {
  register(registration: Registration, idempotencyKey: string, options?: RequestOptions): Promise<UserAccount>;
}

export interface AccountCloser {
  /** `DELETE /auth/me`: segundo paso de la baja, siempre después de ProfileEraser.eraseMine. Idempotente. */
  closeMine(options?: RequestOptions): Promise<void>;
}

export interface AdminDirectory {
  /** Solo para tokens con rol admin: permite avisar de que es la última cuenta administradora antes de la baja. */
  activeAdmins(cursor?: string, options?: RequestOptions): Promise<Page<UserAccount>>;
}

export interface ProfileReader {
  mine(options?: RequestOptions): Promise<Profile>;
}

export interface ProfileEditor {
  update(update: ProfileUpdate, options?: RequestOptions): Promise<Profile>;
}

export interface ProfileEraser {
  /** `DELETE /profiles/me`: primer paso de la baja. Idempotente. */
  eraseMine(options?: RequestOptions): Promise<void>;
}
