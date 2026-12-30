/** Cada evento de history, contado en español aunque a su payload le falte algo. */
import { describe, expect, it } from 'vitest';
import type { ActivityEvent, ActivityEventType } from '../../../src/domain/activity';
import { activityItem } from '../../../src/interfaces/ui/activity/activityItem';
import { h } from '../../../src/interfaces/ui/dom';
import { when } from '../../../src/interfaces/ui/labels';
import { activityEvent } from '../../fixtures';
import { factsOf } from './support';

function seen(overrides: Partial<ActivityEvent>) {
  const item = activityItem(activityEvent(overrides), (zoneId) => h('span', {}, `Zona ${zoneId}`));
  return { title: item.querySelector('h3')?.textContent, facts: factsOf(item), text: item.textContent };
}

const EVENT = { Fecha: when('2026-12-01T09:02:30.000Z') };

describe('events of the user', () => {
  it('a finished ride tells where, how long and how much, as rides calculated it', () => {
    const payload = { vehicleType: 'SCOOTER', durationSeconds: 1350, preliminaryCost: { amount: 4.91, currency: 'EUR' } };

    expect(seen({ eventType: 'RideFinished', payload })).toMatchObject({
      title: 'Viaje terminado',
      facts: { ...EVENT, Vehículo: 'Patinete veh-0042', Destino: 'Zona mesa-y-lopez', Duración: '22 min 30 s', Coste: '4,91\u00a0€' },
    });
  });

  it('a started ride has neither a cost nor a duration', () => {
    const payload = { rideId: 'ride-0456', vehicleType: 'BIKE' };

    expect(seen({ eventType: 'RideStarted', payload })).toMatchObject({
      title: 'Viaje empezado',
      facts: { ...EVENT, Vehículo: 'Bicicleta veh-0042', Origen: 'Zona mesa-y-lopez' },
    });
    expect(Object.keys(seen({ eventType: 'RideStarted', payload }).facts)).toEqual(['Fecha', 'Vehículo', 'Origen']);
  });

  it('a reservation tells until when it was valid', () => {
    const expiresAt = '2026-12-01T09:15:00.000Z';

    expect(seen({ eventType: 'VehicleReserved', payload: { expiresAt } })).toMatchObject({
      title: 'Vehículo reservado',
      facts: { 'Válida hasta': when(expiresAt) },
    });
  });

  it('a cancellation shows the reason that the user wrote', () => {
    const { title, facts } = seen({ eventType: 'ReservationCancelled', payload: { reason: 'He cambiado de planes' } });

    expect([title, facts.Motivo]).toEqual(['Reserva cancelada', 'He cambiado de planes']);
  });

  it('a cancellation by the system is explained without its technical reason', () => {
    const reason = 'SYSTEM_COMPENSATION: vehicle taken by concurrent ride ride-0458';
    const { facts, text } = seen({ eventType: 'ReservationCancelled', payload: { reason } });

    expect(facts.Motivo).toBe('La canceló el sistema porque coincidía con un viaje');
    expect(text).not.toMatch(/SYSTEM_COMPENSATION|ride-0458/);
  });
});

describe('any event', () => {
  /** Escrita aparte de la app, para que un cambio de texto sea siempre a propósito. */
  const TITLES: Record<ActivityEventType, string> = {
    VehicleReserved: 'Vehículo reservado',
    ReservationCancelled: 'Reserva cancelada',
    ReservationExpired: 'Reserva caducada',
    RideStarted: 'Viaje empezado',
    RideFinished: 'Viaje terminado',
    VehiclePurchased: 'Vehículo nuevo en la flota',
    VehicleBatteryLow: 'Vehículo con la batería baja',
    VehicleWithdrawnForMaintenance: 'Vehículo retirado para mantenimiento',
    VehicleReturnedToService: 'Vehículo de vuelta en servicio',
    RelocationOrderCreated: 'Traslado de vehículos pedido',
    RelocationOrderCompleted: 'Traslado de vehículos completado',
    VehicleRetired: 'Vehículo dado de baja de la flota',
  };
  const types = Object.keys(TITLES) as ActivityEventType[];

  it('is told in Spanish', () => {
    expect(Object.fromEntries(types.map((eventType) => [eventType, seen({ eventType }).title]))).toEqual(TITLES);
  });

  it.each<[ActivityEventType, string]>([
    ['RideStarted', 'Origen'],
    ['RideFinished', 'Destino'],
    ['RelocationOrderCreated', 'Destino'],
    ['RelocationOrderCompleted', 'Destino'],
    ['VehicleReserved', 'Zona'],
  ])('%s says that its zone is «%s»', (eventType, name) => {
    expect(seen({ eventType, payload: {} }).facts).toHaveProperty(name, 'Zona mesa-y-lopez');
  });

  it('is dated when it happened, not when history recorded it', () => {
    const { facts } = seen({ timestamp: '2026-12-01T09:02:30.000Z', recordedAt: '2026-12-01T11:45:00.000Z' });

    expect(facts.Fecha).toBe(when('2026-12-01T09:02:30.000Z'));
  });

  it.each(types)('%s does without everything that is optional', (eventType) => {
    const { facts } = seen({ eventType, vehicleId: null, zoneId: null, payload: {} });

    expect(facts).toEqual(EVENT);
  });

  it.each(types)('%s ignores what it does not understand', (eventType) => {
    const payload = {
      vehicleType: 'constructor',
      durationSeconds: 'long',
      preliminaryCost: { amount: '4', currency: 'EUR' },
      expiresAt: 7,
      reason: { text: 'x' },
    };

    expect(seen({ eventType, payload }).facts).toMatchObject({ ...EVENT, Vehículo: 'veh-0042' });
    expect(Object.keys(seen({ eventType, payload }).facts)).toHaveLength(3);
  });

  it.each([
    ['a date that is not a date', { expiresAt: 'ayer' }],
    ['a negative duration', { durationSeconds: -5 }],
  ])('leaves out %s', (_name, payload) => {
    expect(Object.keys(seen({ eventType: 'RideFinished', payload }).facts)).toEqual(['Fecha', 'Vehículo', 'Destino']);
  });

  it('a duration of 0 is a duration', () => {
    expect(seen({ eventType: 'RideFinished', payload: { durationSeconds: 0 } }).facts.Duración).toBe('0 s');
  });

  it('the technical reason of the maintenance team is not shown', () => {
    const { facts } = seen({ eventType: 'VehicleWithdrawnForMaintenance', payload: { reason: 'LOW_BATTERY' } });

    expect(facts).not.toHaveProperty('Motivo');
  });

  it('of a type that the app does not know yet still has a text', () => {
    expect(seen({ eventType: 'SomethingNew' as ActivityEventType }).title).toBe('Otra actividad');
  });
});
