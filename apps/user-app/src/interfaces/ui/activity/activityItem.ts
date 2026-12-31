/** Un evento de history contado en español. Su payload es libre: lo que falte o no se entienda se omite. */
import { payloadMoney, payloadNumber, payloadText, type ActivityEvent } from '../../../domain/activity';
import { VEHICLE_TYPES } from '../../../domain/fleet';
import { cancelledBySystem } from '../../../domain/reservation';
import { h } from '../dom';
import { duration, money, vehicleName, when } from '../labels';
import { details } from '../pieces';
import { ACTIVITY, OTHER_ACTIVITY } from './labels';

export function activityItem(event: ActivityEvent, zone: (zoneId: string) => HTMLElement): HTMLLIElement {
  const text = ACTIVITY[event.eventType] ?? OTHER_ACTIVITY;
  const cost = payloadMoney(event, 'preliminaryCost');
  const seconds = payloadNumber(event, 'durationSeconds');
  const expiresAt = payloadText(event, 'expiresAt');
  return h(
    'li',
    { class: 'card' },
    h('header', {}, h('h3', {}, text.title)),
    details([
      ['Fecha', when(event.timestamp)],
      ['Vehículo', vehicle(event)],
      [text.zone, event.zoneId && zone(event.zoneId)],
      ['Válida hasta', expiresAt && !Number.isNaN(Date.parse(expiresAt)) && when(expiresAt)],
      ['Duración', seconds !== null && seconds >= 0 && duration(seconds)],
      ['Coste', cost && money(cost)],
      ['Motivo', event.eventType === 'ReservationCancelled' && cancellationReason(event)],
    ]),
  );
}

function vehicle(event: ActivityEvent): string | null {
  const { vehicleId } = event;
  const vehicleType = VEHICLE_TYPES.find((known) => known === payloadText(event, 'vehicleType'));
  return vehicleId && vehicleType ? vehicleName({ vehicleType, vehicleId }) : vehicleId;
}

function cancellationReason(event: ActivityEvent): string | null {
  const reason = payloadText(event, 'reason');
  return cancelledBySystem({ cancellationReason: reason }) ? 'La canceló el sistema porque coincidía con un viaje' : reason;
}
