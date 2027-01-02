/** Reglas puras de cuenta, perfil, incidencias y actividad: límites del contrato y lectura defensiva. */
import { describe, expect, it } from 'vitest';
import { emailProblem, fullNameProblem, passwordProblem } from '../../src/domain/account';
import { payloadMoney, payloadNumber, payloadText, type ActivityEvent } from '../../src/domain/activity';
import { descriptionProblem, isClosed } from '../../src/domain/incident';
import { changesBetween, phoneProblem } from '../../src/domain/profile';
import { activityEvent, incidents, profile } from '../fixtures';

describe('account data', () => {
  it.each(['laura@example.com', 'a.b+c@sub.example.es'])('accepts the email %s', (email) => {
    expect(emailProblem(email)).toBeNull();
  });

  it.each(['', '  ', 'laura', 'laura@', 'laura@example', 'laura@example..com', 'la ura@example.com', `${'a'.repeat(250)}@b.es`])(
    'rejects the email "%s"',
    (email) => {
      expect(emailProblem(email)).not.toBeNull();
    },
  );

  it('the password takes from 8 to 128 characters, counted as characters and not as UTF-16 units', () => {
    expect(passwordProblem('a'.repeat(7))).toMatch(/al menos 8/);
    expect(passwordProblem('a'.repeat(8))).toBeNull();
    expect(passwordProblem('🚲'.repeat(7))).toMatch(/al menos 8/);
    expect(passwordProblem('🚲'.repeat(128))).toBeNull();
    expect(passwordProblem('a'.repeat(129))).toMatch(/máximo 128/);
  });

  it('the spaces of the password count like any other character, because the service does not trim it', () => {
    expect(passwordProblem(' '.repeat(8))).toBeNull();
    expect(passwordProblem('')).toMatch(/obligatorio/);
    expect(passwordProblem('  ')).toMatch(/al menos 8/);
  });

  it('the name takes from 1 to 120 characters and cannot be blank', () => {
    expect(fullNameProblem('Ana')).toBeNull();
    expect(fullNameProblem('   ')).toMatch(/obligatorio/);
    expect(fullNameProblem('a'.repeat(121))).toMatch(/máximo 120/);
  });
});

describe('profile', () => {
  it.each([['+34 612 345 678', true], ['612-345-678', true], ['12345', false], ['+34 612 345 678 901 234', false], ['612a45678', false]])(
    'phone %s valid: %s',
    (phone, valid) => {
      expect(phoneProblem(phone) === null).toBe(valid);
    },
  );

  it('sends only what changes, and null to clear a value', () => {
    const current = profile();
    const { fullName, preferredVehicleType, homeZoneId, notificationsEnabled } = current;

    expect(changesBetween(current, { fullName, preferredVehicleType, homeZoneId, notificationsEnabled, phone: null })).toEqual({
      phone: null,
    });
    expect(changesBetween(current, current)).toEqual({});
  });
});

describe('incident', () => {
  it('is closed once resolved or rejected', () => {
    expect([incidents.open(), incidents.inProgress(), incidents.resolved(), incidents.rejected()].map(isClosed)).toEqual([
      false,
      false,
      true,
      true,
    ]);
  });

  it('the description takes from 1 to 1000 characters', () => {
    expect(descriptionProblem('')).toMatch(/obligatorio/);
    expect(descriptionProblem('a'.repeat(1000))).toBeNull();
    expect(descriptionProblem('a'.repeat(1001))).toMatch(/máximo 1000/);
  });
});

describe('activity payload', () => {
  it('reads the values that have the expected type', () => {
    const event = activityEvent();

    expect(payloadText(event, 'rideId')).toBe('ride-0456');
    expect(payloadNumber(event, 'durationSeconds')).toBe(1350);
    expect(payloadMoney(event, 'preliminaryCost')).toEqual({ amount: 4.91, currency: 'EUR' });
  });

  it.each([
    ['nothing', {}],
    ['null', { value: null }],
    ['another type', { value: ['x'] }],
    ['incomplete money', { value: { amount: 3 } }],
    ['money in another currency', { value: { amount: 3, currency: 'USD' } }],
  ])('returns null when the payload has %s', (_name, payload) => {
    const event = activityEvent({ payload });

    expect(payloadText(event, 'value')).toBeNull();
    expect(payloadNumber(event, 'value')).toBeNull();
    expect(payloadMoney(event, 'value')).toBeNull();
  });

  it.each([null, undefined])('an event whose payload is %s only loses its own data', (payload) => {
    const event = { ...activityEvent(), payload } as unknown as ActivityEvent;

    expect([payloadText(event, 'value'), payloadNumber(event, 'value'), payloadMoney(event, 'value')]).toEqual([null, null, null]);
  });
});
