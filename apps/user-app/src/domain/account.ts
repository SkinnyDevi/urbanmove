/** Cuenta de acceso (identity): alta, credenciales y las reglas que deben cumplir antes de enviarlas. */
import { lengthProblem, textProblem } from './validation';

export type Role = 'user' | 'maintenance' | 'admin';

export interface Credentials {
  email: string;
  password: string;
}

export interface Registration extends Credentials {
  fullName: string;
}

interface AccountDetails {
  userId: string;
  roles: Role[];
  createdAt: string;
  updatedAt: string;
}

export interface ActiveAccount extends AccountDetails {
  status: 'ACTIVE';
  email: string;
  deletedAt: null;
}

/** Al darse de baja, identity borra el correo de la cuenta. */
export interface DeletedAccount extends AccountDetails {
  status: 'DELETED';
  email: null;
  deletedAt: string;
}

export type UserAccount = ActiveAccount | DeletedAccount;

export interface LoginResult {
  accessToken: string;
  tokenType: 'Bearer';
  expiresIn: number;
  user: UserAccount;
}

const EMAIL_LIMITS = { min: 1, max: 254 };
const PASSWORD_LIMITS = { min: 8, max: 128 };
const FULL_NAME_LIMITS = { min: 1, max: 120 };
const EMAIL = /^[^\s@]+@[^\s@.]+(\.[^\s@.]+)+$/;

/** Solo descarta los errores evidentes: el formato exacto lo decide identity. */
export function emailProblem(email: string): string | null {
  return textProblem(email, EMAIL_LIMITS) ?? (EMAIL.test(email) ? null : 'Escribe un correo válido, como nombre@ejemplo.com');
}

/**
 * Para el alta: identity no recorta la contraseña, así que los espacios valen. Al entrar basta con que haya algo escrito:
 * el resto lo decide identity.
 */
export function passwordProblem(password: string): string | null {
  return lengthProblem(password, PASSWORD_LIMITS);
}

export function fullNameProblem(fullName: string): string | null {
  return textProblem(fullName, FULL_NAME_LIMITS);
}
