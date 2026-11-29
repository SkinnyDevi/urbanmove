/** Pestaña de flota: vehículos de una zona por batería (telemetry) y abrir una orden de mantenimiento a mano. */
import type { FleetWorkflow } from '../../application/fleetWorkflow';
import type { MaintenanceWorkflow } from '../../application/maintenanceWorkflow';
import { batteryLevel, MAINTENANCE_REASONS, type MaintenanceReason, type VehicleTelemetry } from '../../domain/fleet';
import { h, replaceChildren, select } from './dom';
import { REASON, VEHICLE_TYPE, when } from './labels';
import type { Notifier } from './notifier';

export class FleetView {
  readonly element = h('section', { class: 'view' });
  private readonly list = h('div', { class: 'list' });
  private readonly more = h('button', { type: 'button', class: 'secondary', hidden: true }, 'Cargar más');
  private readonly zone = select([], '', { 'aria-label': 'Zona' });
  private readonly below = h('input', { type: 'number', min: 1, max: 101, value: 30, 'aria-label': 'Batería por debajo de' });
  private cursor: string | undefined;

  constructor(
    private readonly fleet: FleetWorkflow,
    private readonly maintenance: MaintenanceWorkflow,
    private readonly notifier: Notifier,
  ) {
    this.zone.addEventListener('change', () => void this.load(false));
    this.more.addEventListener('click', () => void this.load(true));
    this.element.append(
      h(
        'form',
        { class: 'toolbar', onsubmit: (e: Event) => { e.preventDefault(); void this.load(false); } },
        this.zone,
        h('label', { class: 'inline' }, 'Batería <', this.below, '%'),
        h('button', { type: 'submit', class: 'secondary' }, 'Buscar'),
      ),
      this.list,
      this.more,
    );
  }

  async refresh(): Promise<void> {
    await this.notifier.guard(async () => {
      if (this.zone.options.length === 0) {
        const zones = await this.fleet.allZones();
        this.zone.append(...zones.map((z) => h('option', { value: z.zoneId }, z.name)));
      }
    });
    if (this.zone.value) {
      await this.load(false);
    }
  }

  private async load(append: boolean): Promise<void> {
    await this.notifier.guard(async () => {
      const limit = this.below.value === '' ? undefined : Number(this.below.value);
      const page = await this.fleet.vehicles(this.zone.value, limit, append ? this.cursor : undefined);
      if (!append) {
        replaceChildren(this.list, page.items.length === 0 ? h('p', { class: 'empty' }, 'Ningún vehículo cumple el filtro.') : null);
      }
      this.list.append(...page.items.map((vehicle) => this.card(vehicle)));
      this.cursor = page.nextCursor ?? undefined;
      this.more.hidden = !this.cursor;
    });
  }

  private card(vehicle: VehicleTelemetry): HTMLElement {
    const level = batteryLevel(vehicle);
    const card = h(
      'article',
      { class: 'card vehicle' },
      h(
        'header',
        {},
        h('strong', {}, vehicle.vehicleId),
        h('span', { class: `battery battery-${level}` }, vehicle.batteryLevel == null ? 'sin datos' : `${vehicle.batteryLevel} %`),
      ),
      h('meter', { min: 0, max: 100, low: 15, high: 30, optimum: 100, value: vehicle.batteryLevel ?? 0 }),
      h(
        'dl',
        {},
        h('dt', {}, 'Tipo'),
        h('dd', {}, VEHICLE_TYPE[vehicle.vehicleType] ?? vehicle.vehicleType),
        h('dt', {}, 'Desde el taller'),
        h('dd', {}, `${vehicle.kmSinceService.toFixed(1)} km · ${vehicle.ridesSinceService} viajes`),
        h('dt', {}, 'Aviso'),
        h('dd', {}, vehicle.batteryAlert === 'LOW_REPORTED' ? 'Batería baja avisada' : 'Normal'),
        h('dt', {}, 'Última lectura'),
        h('dd', {}, when(vehicle.lastReadingAt)),
      ),
    );
    const open = h('button', { type: 'button', class: 'secondary', onclick: () => this.openForm(card, vehicle, open) }, 'Abrir orden');
    card.append(h('div', { class: 'actions' }, open));
    return card;
  }

  private openForm(card: HTMLElement, vehicle: VehicleTelemetry, open: HTMLButtonElement): void {
    const reason = select(MAINTENANCE_REASONS.map((r) => ({ value: r, label: REASON[r] })), 'INSPECTION', { 'aria-label': 'Motivo' });
    const notes = h('textarea', { rows: 2, maxlength: 1000, placeholder: 'Notas (opcional)', 'aria-label': 'Notas' });
    const form = h(
      'form',
      {
        class: 'inline-form',
        onsubmit: (event: Event) => {
          event.preventDefault();
          void this.submit(form, vehicle, reason.value as MaintenanceReason, notes.value.trim());
        },
      },
      h('label', {}, 'Motivo'),
      reason,
      notes,
      h('button', { type: 'submit', class: 'primary' }, 'Abrir orden'),
      h('button', { type: 'button', class: 'secondary', onclick: () => { form.remove(); open.hidden = false; } }, 'Volver'),
    );
    open.hidden = true;
    card.append(form);
  }

  private async submit(form: HTMLFormElement, vehicle: VehicleTelemetry, reason: MaintenanceReason, notes: string): Promise<void> {
    form.querySelectorAll('button').forEach((b) => (b.disabled = true));
    await this.notifier.guard(async () => {
      const result = await this.maintenance.open({
        vehicleId: vehicle.vehicleId,
        vehicleType: vehicle.vehicleType,
        reason,
        zoneId: vehicle.zoneId,
        notes: notes || undefined,
      });
      this.notifier.ok(result.kind === 'created'
        ? `Orden ${result.order.maintenanceOrderId} abierta`
        : `${vehicle.vehicleId} ya tiene una orden activa (${result.orderId})`);
      form.remove();
    });
    form.querySelectorAll('button').forEach((b) => (b.disabled = false));
  }
}
