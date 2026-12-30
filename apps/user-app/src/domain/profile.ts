/** Perfil propio (profiles) y sus cambios: un campo omitido no se toca y null borra su valor. */
import type { VehicleType } from './fleet';

/** `GET /profiles/me` solo devuelve perfiles activos (404 tras la baja), por eso correo y nombre nunca son null. */
export interface Profile {
  userId: string;
  email: string;
  fullName: string;
  phone: string | null;
  preferredVehicleType: VehicleType | null;
  homeZoneId: string | null;
  notificationsEnabled: boolean;
  status: 'ACTIVE';
  version: number;
  createdAt: string;
  updatedAt: string;
  deletedAt: null;
}

const EDITABLE_FIELDS = ['fullName', 'phone', 'preferredVehicleType', 'homeZoneId', 'notificationsEnabled'] as const;

export type EditableProfile = Pick<Profile, (typeof EDITABLE_FIELDS)[number]>;

export type ProfileChanges = Partial<EditableProfile>;

/** `version` es la que se leyó: si otra pestaña guardó antes, profiles responde concurrent-update. */
export interface ProfileUpdate extends ProfileChanges {
  version: number;
}

const PHONE = /^\+?[0-9 -]{6,20}$/;

export function phoneProblem(phone: string): string | null {
  return PHONE.test(phone) ? null : 'Escribe un teléfono válido: de 6 a 20 cifras, con espacios o guiones y un + opcional';
}

/** Solo los campos que cambian respecto al perfil leído; sin cambios devuelve un objeto vacío. */
export function changesBetween(current: Profile, desired: EditableProfile): ProfileChanges {
  const changed = EDITABLE_FIELDS.filter((field) => desired[field] !== current[field]);
  return Object.fromEntries(changed.map((field) => [field, desired[field]])) as ProfileChanges;
}
