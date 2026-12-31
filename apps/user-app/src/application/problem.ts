/** Problemas RFC 7807 que la app sabe distinguir: cómo se leen de la respuesta y qué se le dice a la persona. */
import { VEHICLE_STATES, type VehicleState } from '../domain/fleet';

export interface FieldError {
  field: string;
  message: string;
}

/** Los campos extra son opcionales incluso donde el contrato los exige: llegan de la red y se validan uno a uno. */
export type Problem =
  | { kind: 'active-reservation-exists'; existingReservationId?: string }
  | { kind: 'active-ride-exists'; existingRideId?: string }
  | { kind: 'vehicle-not-available'; vehicleId?: string; currentState?: VehicleState }
  | { kind: 'invalid-state-transition'; currentState?: string; action?: string }
  | { kind: 'validation'; errors: readonly FieldError[] }
  | { kind: PlainKind };

type PlainKind =
  | 'network'
  | 'invalid-credentials'
  | 'email-already-registered'
  | 'concurrent-update'
  | 'idempotency-key-reused'
  | 'last-admin'
  | 'dependency-unavailable'
  | 'not-found'
  | 'unauthorized'
  | 'forbidden'
  | 'unknown';

type Kind = Problem['kind'];

const MESSAGES: Record<Kind, string> = {
  network: 'No hay conexión con el servicio. Vuelve a intentarlo.',
  'invalid-credentials': 'El correo o la contraseña no son correctos.',
  'email-already-registered': 'Ya hay una cuenta con ese correo. Prueba a entrar.',
  'active-reservation-exists': 'Ya tienes una reserva activa.',
  'active-ride-exists': 'Ya tienes un viaje en curso.',
  'vehicle-not-available': 'Ese vehículo ya no está disponible. Elige otro.',
  'invalid-state-transition': 'Esa acción ya no es posible porque el estado ha cambiado. Vuelve a cargar la pantalla.',
  'concurrent-update': 'Se ha guardado otro cambio a la vez. Vuelve a cargar los datos e inténtalo de nuevo.',
  'idempotency-key-reused': 'No se ha podido repetir la operación. Vuelve a intentarlo.',
  'last-admin': 'Esta es la última cuenta administradora activa y no se puede dar de baja.',
  'dependency-unavailable': 'El servicio no responde en este momento. Inténtalo de nuevo en unos segundos.',
  'not-found': 'No se ha encontrado lo que buscas.',
  validation: 'Hay datos que no son válidos. Revísalos.',
  unauthorized: 'La sesión no es válida. Vuelve a entrar.',
  forbidden: 'No tienes permiso para hacer esto.',
  unknown: 'Ha ocurrido un error en el servicio. Inténtalo de nuevo más tarde.',
};

const FIELD_NAMES: Record<string, string> = {
  email: 'correo',
  password: 'contraseña',
  fullName: 'nombre',
  phone: 'teléfono',
  preferredVehicleType: 'vehículo preferido',
  homeZoneId: 'zona habitual',
  vehicleId: 'vehículo',
  reason: 'motivo',
  destinationZoneId: 'zona de destino',
  distanceKm: 'distancia',
  type: 'tipo',
  description: 'descripción',
  location: 'ubicación',
};

/** Para respuestas sin un `type` conocido, como un 504 en HTML de nginx. */
const KIND_BY_STATUS: Record<number, Kind> = {
  400: 'validation',
  401: 'unauthorized',
  403: 'forbidden',
  404: 'not-found',
  502: 'dependency-unavailable',
  503: 'dependency-unavailable',
  504: 'dependency-unavailable',
};

export function problemFrom(status: number, body: Readonly<Record<string, unknown>>): Problem {
  const kind = kindOf(status, body.type);
  switch (kind) {
    case 'active-reservation-exists':
      return { kind, existingReservationId: textLike(body.existingReservationId, /^res-[a-z0-9-]+$/) };
    case 'active-ride-exists':
      return { kind, existingRideId: textLike(body.existingRideId, /^ride-[a-z0-9-]+$/) };
    case 'vehicle-not-available':
      return {
        kind,
        vehicleId: textLike(body.vehicleId, /^veh-[a-z0-9-]+$/),
        currentState: VEHICLE_STATES.find((state) => state === body.currentState),
      };
    case 'invalid-state-transition':
      return { kind, currentState: textLike(body.currentState), action: textLike(body.action) };
    case 'validation':
      return { kind, errors: fieldErrors(body.errors) };
    default:
      return { kind };
  }
}

/** Texto en español por tipo de problema: el `detail` del servicio está en inglés y no se enseña. */
export function problemMessage(problem: Problem): string {
  if (problem.kind !== 'validation') {
    return MESSAGES[problem.kind];
  }
  const names = new Set(problem.errors.map(({ field }) => knownField(field, FIELD_NAMES)));
  const known = [...names].filter((name) => name !== undefined).map((name) => FIELD_NAMES[name]);
  if (known.length === 0) {
    return MESSAGES.validation;
  }
  return `Revisa estos datos: ${known.join(', ')}${known.length < names.size ? ' y algún otro' : ''}.`;
}

/** El campo rechazado o, si es una parte de otro (`location.lat`), ese otro; undefined si no se conoce ninguno de los dos. */
export function knownField(rejected: string, known: Readonly<Record<string, unknown>>): string | undefined {
  return [rejected, rejected.split('.')[0]].find((name) => Object.hasOwn(known, name));
}

function kindOf(status: number, type: unknown): Kind {
  const slug = typeof type === 'string' ? type.replace(/^\/problems\//, '') : '';
  return isKind(slug) ? slug : (KIND_BY_STATUS[status] ?? 'unknown');
}

function isKind(slug: string): slug is Kind {
  return Object.hasOwn(MESSAGES, slug);
}

function textLike(value: unknown, pattern = /./): string | undefined {
  return typeof value === 'string' && pattern.test(value) ? value : undefined;
}

function fieldErrors(value: unknown): FieldError[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.filter(
    (item: Partial<FieldError> | null): item is FieldError => typeof item?.field === 'string' && typeof item.message === 'string',
  );
}
