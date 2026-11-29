/** Pestaña de mantenimiento: bandeja de órdenes activas y botones con las acciones que admite cada estado. */
import type { FleetWorkflow } from '../../application/fleetWorkflow';
import type { MaintenanceWorkflow } from '../../application/maintenanceWorkflow';
import type { Zone } from '../../domain/fleet';
import {
  ACTIVE_MAINTENANCE_STATUSES,
  isAssignedTo,
  maintenanceActions,
  needsReason,
  needsZone,
  type MaintenanceAction,
  type MaintenanceOrder,
} from '../../domain/maintenanceOrder';
import { h, replaceChildren, select } from './dom';
import { MAINTENANCE_ACTION, MAINTENANCE_STATUS, REASON, VEHICLE_TYPE, when } from './labels';
import type { Notifier } from './notifier';

export class MaintenanceView {
  readonly element = h('section', { class: 'view' });
  private readonly list = h('div', { class: 'list' });
  private readonly more = h('button', { type: 'button', class: 'secondary', hidden: true }, 'Cargar más');
  private readonly onlyMine = h('input', { type: 'checkbox', id: 'mnt-mine' });
  private readonly zoneFilter = select([{ value: '', label: 'Todas las zonas' }], '', { 'aria-label': 'Zona' });
  private zones: Zone[] = [];
  private cursor: string | undefined;

  constructor(
    private readonly workflow: MaintenanceWorkflow,
    private readonly fleet: FleetWorkflow,
    private readonly notifier: Notifier,
    private readonly technicianId: string,
  ) {
    this.zoneFilter.addEventListener('change', () => void this.refresh());
    this.onlyMine.addEventListener('change', () => void this.refresh());
    this.more.addEventListener('click', () => void this.load(true));
    this.element.append(
      h(
        'div',
        { class: 'toolbar' },
        this.zoneFilter,
        h('label', { class: 'check' }, this.onlyMine, 'Solo las mías'),
        h('button', { type: 'button', class: 'secondary', onclick: () => void this.refresh() }, 'Actualizar'),
      ),
      this.list,
      this.more,
    );
  }

  async refresh(): Promise<void> {
    await this.notifier.guard(async () => {
      if (this.zones.length === 0) {
        this.zones = await this.fleet.allZones();
        this.zoneFilter.append(...this.zones.map((z) => h('option', { value: z.zoneId }, z.name)));
      }
    });
    await this.load(false);
  }

  private async load(append: boolean): Promise<void> {
    await this.notifier.guard(async () => {
      const page = await this.workflow.inbox({
        zoneId: this.zoneFilter.value,
        onlyMine: this.onlyMine.checked,
        cursor: append ? this.cursor : undefined,
      });
      if (!append) {
        replaceChildren(this.list, page.items.length === 0 ? h('p', { class: 'empty' }, 'No hay órdenes activas.') : null);
      }
      this.list.append(...page.items.map((order) => this.card(order)));
      this.cursor = page.nextCursor ?? undefined;
      this.more.hidden = !this.cursor;
    });
  }

  private card(order: MaintenanceOrder): HTMLElement {
    const card = h(
      'article',
      { class: `card order status-${order.status.toLowerCase()}` },
      h(
        'header',
        {},
        h('strong', {}, order.vehicleId),
        h('span', { class: 'badge' }, MAINTENANCE_STATUS[order.status]),
      ),
      h(
        'dl',
        {},
        h('dt', {}, 'Motivo'),
        h('dd', {}, REASON[order.reason] ?? order.reason),
        h('dt', {}, 'Vehículo'),
        h('dd', {}, VEHICLE_TYPE[order.vehicleType] ?? order.vehicleType),
        h('dt', {}, 'Zona'),
        h('dd', {}, this.zoneName(order.zoneId)),
        h('dt', {}, 'Abierta'),
        h('dd', {}, when(order.createdAt)),
        h('dt', {}, 'Técnico'),
        h('dd', {}, order.technicianId ? (isAssignedTo(order, this.technicianId) ? 'Tú' : order.technicianId) : '—'),
      ),
      order.notes ? h('p', { class: 'notes' }, order.notes) : null,
    );
    const actions = h('div', { class: 'actions' });
    for (const action of maintenanceActions(order)) {
      actions.append(
        h(
          'button',
          {
            type: 'button',
            class: action === 'cancel' ? 'danger' : 'primary',
            onclick: () => this.start(card, actions, order, action),
          },
          MAINTENANCE_ACTION[action],
        ),
      );
    }
    card.append(actions);
    return card;
  }

  private start(card: HTMLElement, actions: HTMLElement, order: MaintenanceOrder, action: MaintenanceAction): void {
    if (!needsZone(action) && !needsReason(action)) {
      void this.run(card, actions, order, action, {});
      return;
    }
    const input = needsZone(action)
      ? select(this.zones.map((z) => ({ value: z.zoneId, label: z.name })), order.zoneId, { 'aria-label': 'Zona de destino' })
      : h('textarea', { rows: 2, maxlength: 500, placeholder: 'Motivo de la cancelación', 'aria-label': 'Motivo' });
    const form = h(
      'form',
      {
        class: 'inline-form',
        onsubmit: (event: Event) => {
          event.preventDefault();
          const value = input.value;
          void this.run(card, actions, order, action, needsZone(action) ? { zoneId: value } : { reason: value });
        },
      },
      h('label', {}, needsZone(action) ? '¿Dónde lo dejas?' : '¿Por qué se cancela?'),
      input,
      h('button', { type: 'submit', class: needsReason(action) ? 'danger' : 'primary' }, MAINTENANCE_ACTION[action]),
      h('button', { type: 'button', class: 'secondary', onclick: () => form.remove() }, 'Volver'),
    );
    card.querySelector('.inline-form')?.remove();
    card.append(form);
  }

  private async run(card: HTMLElement, actions: HTMLElement, order: MaintenanceOrder, action: MaintenanceAction,
                    input: { zoneId?: string; reason?: string }): Promise<void> {
    card.querySelectorAll('button').forEach((b) => (b.disabled = true));
    await this.notifier.guard(async () => {
      const updated = await this.workflow.perform(order, action, input);
      this.notifier.ok(`${updated.vehicleId}: ${MAINTENANCE_STATUS[updated.status]}`);
      card.replaceWith(ACTIVE_MAINTENANCE_STATUSES.includes(updated.status) ? this.card(updated) : h('span'));
    });
    if (card.isConnected) {
      card.querySelectorAll('button').forEach((b) => (b.disabled = false));
      actions.hidden = false;
    }
  }

  private zoneName(zoneId: string): string {
    return this.zones.find((z) => z.zoneId === zoneId)?.name ?? zoneId;
  }
}
