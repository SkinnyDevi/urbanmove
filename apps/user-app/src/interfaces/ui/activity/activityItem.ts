/** Un evento de history contado en español. Su payload es libre: lo que falte o no se entienda se omite. */
import { payloadMoney, payloadNumber, payloadText, type ActivityEvent } from '../../../domain/activity';
import { VEHICLE_TYPES } from '../../../domain/fleet';
import { h } from '../dom';
import { duration, money, VEHICLE_TYPE, when } from '../labels';
import { ACTIVITY, OTHER_ACTIVITY } from './labels';
import { facts, type ZoneLabel } from './pieces';

/** Así marca reservations las cancelaciones que hace él mismo: el resto del motivo es técnico y no se enseña. */
const SYSTEM_COMPENSATION = 'SYSTEM_COMPENSATION:';

export function activityItem(event: ActivityEvent, zone: ZoneLabel): HTMLLIElement {
  const text = ACTIVITY[event.eventType] ?? OTHER_ACTIVITY;
  const cost = payloadMoney(event, 'preliminaryCost');
  const seconds = payloadNumber(event, 'durationSeconds');
  const expiresAt = payloadText(event, 'expiresAt');
  return h(
    'li',
    { class: 'card' },
    h('h3', {}, text.title),
    facts([
      ['Fecha', when(event.timestamp)],
      ['Vehículo', vehicle(event)],
      [text.zone, event.zoneId && zone(event.zoneId)],
      ['Válida hasta', expiresAt && when(expiresAt)],
      ['Duración', seconds !== null && duration(seconds)],
      ['Coste', cost && money(cost)],
      ['Motivo', event.eventType === 'ReservationCancelled' && cancellationReason(event)],
    ]),
  );
}

function vehicle(event: ActivityEvent): string | null {
  const type = VEHICLE_TYPES.find((known) => known === payloadText(event, 'vehicleType'));
  return event.vehicleId && (type ? `${VEHICLE_TYPE[type]} ${event.vehicleId}` : event.vehicleId);
}

function cancellationReason(event: ActivityEvent): string | null {
  const reason = payloadText(event, 'reason');
  return reason?.startsWith(SYSTEM_COMPENSATION) ? 'La canceló el sistema porque coincidía con un viaje' : reason;
}
