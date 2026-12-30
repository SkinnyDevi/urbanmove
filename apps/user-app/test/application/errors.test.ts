/** Problemas RFC 7807: lectura desconfiada de la respuesta y mensajes en español por tipo. */
import { describe, expect, it } from 'vitest';
import { ApiError, CancelledError, errorNotice, isDoubtful, UserFacingError } from '../../src/application/apiError';
import { problemFrom, problemMessage } from '../../src/application/problem';
import { InvalidSessionError } from '../../src/domain/session';
import { CORRELATION_ID, problemBody } from '../fixtures';

function apiError(status: number, slug: string, extra: Record<string, unknown> = {}): ApiError {
  const body = problemBody(status, slug, extra);
  return new ApiError({ status, problem: problemFrom(status, body), correlationId: CORRELATION_ID, detail: String(body.detail) });
}

describe('known problems', () => {
  it.each([
    [409, 'active-reservation-exists', { existingReservationId: 'res-1' }],
    [409, 'active-ride-exists', { existingRideId: 'ride-1' }],
    [409, 'vehicle-not-available', { vehicleId: 'veh-1', currentState: 'RESERVED' }],
    [409, 'invalid-state-transition', { currentState: 'EXPIRED', action: 'CANCEL' }],
    [400, 'validation', { errors: [{ field: 'email', message: 'must be valid' }] }],
  ])('%i %s keeps its own data', (status, kind, extra) => {
    expect(problemFrom(status, problemBody(status, kind, extra))).toEqual({ kind, ...extra });
  });

  it.each([
    'invalid-credentials',
    'email-already-registered',
    'concurrent-update',
    'idempotency-key-reused',
    'last-admin',
    'dependency-unavailable',
    'not-found',
    'unauthorized',
    'forbidden',
  ])('%s is recognised by its type', (kind) => {
    expect(problemFrom(409, problemBody(409, kind))).toEqual({ kind });
  });

  it('the ids of an existing reservation or ride are optional', () => {
    expect(problemFrom(409, problemBody(409, 'active-reservation-exists'))).toEqual({ kind: 'active-reservation-exists' });
    expect(problemFrom(409, problemBody(409, 'active-ride-exists'))).toEqual({ kind: 'active-ride-exists' });
  });

  it('drops extra data that does not have the expected type or format', () => {
    expect(problemFrom(409, problemBody(409, 'active-ride-exists', { existingRideId: 42 }))).toEqual({ kind: 'active-ride-exists' });
    expect(problemFrom(409, problemBody(409, 'active-reservation-exists', { existingReservationId: '../users' }))).toEqual({
      kind: 'active-reservation-exists',
    });
    expect(problemFrom(409, problemBody(409, 'vehicle-not-available', { vehicleId: {}, currentState: 'FLYING' }))).toEqual({
      kind: 'vehicle-not-available',
    });
    expect(problemFrom(400, problemBody(400, 'validation', { errors: [null, 'x', { field: 'a' }, { field: 'b', message: 'c' }] }))).toEqual({
      kind: 'validation',
      errors: [{ field: 'b', message: 'c' }],
    });
    expect(problemFrom(400, problemBody(400, 'validation', { errors: 'many' }))).toEqual({ kind: 'validation', errors: [] });
  });

  it.each([
    [401, { kind: 'unauthorized' }],
    [403, { kind: 'forbidden' }],
    [404, { kind: 'not-found' }],
    [400, { kind: 'validation', errors: [] }],
    [504, { kind: 'dependency-unavailable' }],
    [500, { kind: 'unknown' }],
    [418, { kind: 'unknown' }],
  ])('without a known type, a %i is classified by its status', (status, expected) => {
    expect(problemFrom(status, {})).toEqual(expected);
    expect(problemFrom(status, { type: 'about:blank' })).toEqual(expected);
    expect(problemFrom(status, { type: '/problems/toString' })).toEqual(expected);
  });
});

describe('what the user reads', () => {
  it('names in Spanish the fields to review, without the message of the service', () => {
    const errors = ['email', 'password', 'password', 'somethingInternal'].map((field) => ({ field, message: 'must not be blank' }));

    expect(problemMessage({ kind: 'validation', errors: errors.slice(0, 3) })).toBe('Revisa estos datos: correo, contraseña.');
    expect(problemMessage({ kind: 'validation', errors })).toBe('Revisa estos datos: correo, contraseña y algún otro.');
    const nested = ['location.lat', 'location.lon', 'constructor'].map((field) => ({ field, message: 'x' }));
    expect(problemMessage({ kind: 'validation', errors: nested })).toBe('Revisa estos datos: ubicación y algún otro.');
    expect(problemMessage({ kind: 'validation', errors: [{ field: 'version', message: 'x' }] })).toMatch(/no son válidos/);
  });

  it('never shows the technical detail, but does show the correlationId', () => {
    expect(errorNotice(apiError(409, 'vehicle-not-available'))).toEqual({
      message: 'Ese vehículo ya no está disponible. Elige otro.',
      correlationId: CORRELATION_ID,
    });
  });

  it('says nothing about a cancellation or about a closed session, which has its own notice', () => {
    expect(errorNotice(new CancelledError())).toBeNull();
    expect(errorNotice(new ApiError({ status: 401, problem: { kind: 'unauthorized' }, correlationId: 'c', closedSession: true }))).toBeNull();
  });

  it('shows a 401 that has not closed any session, as nobody else will tell', () => {
    expect(errorNotice(apiError(401, 'unauthorized'))).toEqual({
      message: 'La sesión no es válida. Vuelve a entrar.',
      correlationId: CORRELATION_ID,
    });
  });

  it('shows as they are the messages written by the app, and marks any other error as unexpected', () => {
    expect(errorNotice(new UserFacingError('Elige una zona'))).toEqual({ message: 'Elige una zona' });
    expect(errorNotice(new InvalidSessionError('El token no sirve'))).toEqual({ message: 'El token no sirve' });
    expect(errorNotice(new TypeError('x is undefined'))).toEqual({ message: 'Ha ocurrido un error inesperado.', unexpected: true });
    expect(errorNotice('boom')).toEqual({ message: 'Ha ocurrido un error inesperado.', unexpected: true });
  });
});

describe('api error', () => {
  it.each([
    [0, true],
    [408, true],
    [429, true],
    [500, true],
    [503, true],
    [400, false],
    [404, false],
    [409, false],
  ])('status %i transient: %s', (status, transient) => {
    expect(new ApiError({ status, problem: { kind: 'unknown' }, correlationId: 'c' }).isTransient()).toBe(transient);
  });
});

describe('an operation that may have been applied', () => {
  it.each([
    ['no answer', ApiError.network(CORRELATION_ID, 'timeout'), true],
    ['a failure of the service', apiError(503, 'dependency-unavailable'), true],
    ['a clash with another one, perhaps itself', apiError(409, 'concurrent-update'), true],
    ['a clear refusal', apiError(409, 'vehicle-not-available'), false],
    ['leaving the screen', new CancelledError(), false],
  ])('%s', (_, error, doubtful) => {
    expect(isDoubtful(error)).toBe(doubtful);
  });
});
