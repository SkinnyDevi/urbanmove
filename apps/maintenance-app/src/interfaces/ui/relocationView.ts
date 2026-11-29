/** Pestaña de recolocación: coger una orden, empezarla y completarla eligiendo los vehículos movidos. */
import type { FleetWorkflow } from '../../application/fleetWorkflow';
import type { RelocationWorkflow } from '../../application/relocationWorkflow';
import type { Zone } from '../../domain/fleet';
import { ACTIVE_RELOCATION_STATUSES, isOverdue, type RelocationAction, type RelocationOrder } from '../../domain/relocationOrder';
import { h, replaceChildren } from './dom';
import { RELOCATION_ACTION, RELOCATION_STATUS, VEHICLE_TYPE, when } from './labels';
import type { Notifier } from './notifier';

export class RelocationView {
  readonly element = h('section', { class: 'view' });
  private readonly list = h('div', { class: 'list' });
  private readonly more = h('button', { type: 'button', class: 'secondary', hidden: true }, 'Cargar más');
  private readonly onlyMine = h('input', { type: 'checkbox', id: 'rel-mine' });
  private zones: Zone[] = [];
  private cursor: string | undefined;

  constructor(
    private readonly workflow: RelocationWorkflow,
    private readonly fleet: FleetWorkflow,
    private readonly notifier: Notifier,
  ) {
    this.onlyMine.addEventListener('change', () => void this.refresh());
    this.more.addEventListener('click', () => void this.load(true));
    this.element.append(
      h(
        'div',
        { class: 'toolbar' },
        h('label', { class: 'check' }, this.onlyMine, 'Solo las mías'),
        h('button', { type: 'button', class: 'secondary', onclick: () => void this.refresh() }, 'Actualizar'),
      ),
      this.list,
      this.more,
    );
  }

  async refresh(): Promise<void> {
    await this.notifier.guard(async () => {
      this.zones = this.zones.length ? this.zones : await this.fleet.allZones();
    });
    await this.load(false);
  }

  private async load(append: boolean): Promise<void> {
    await this.notifier.guard(async () => {
      const page = await this.workflow.inbox(this.onlyMine.checked, append ? this.cursor : undefined);
      if (!append) {
        replaceChildren(this.list, page.items.length === 0 ? h('p', { class: 'empty' }, 'No hay recolocaciones pendientes.') : null);
      }
      this.list.append(...page.items.map((order) => this.card(order)));
      this.cursor = page.nextCursor ?? undefined;
      this.more.hidden = !this.cursor;
    });
  }

  private card(order: RelocationOrder): HTMLElement {
    const overdue = isOverdue(order, new Date());
    const card = h(
      'article',
      { class: `card order status-${order.status.toLowerCase()}` },
      h(
        'header',
        {},
        h('strong', {}, `${this.zoneName(order.sourceZoneId)} → ${this.zoneName(order.targetZoneId)}`),
        h('span', { class: 'badge' }, RELOCATION_STATUS[order.status]),
      ),
      h(
        'dl',
        {},
        h('dt', {}, 'Mover'),
        h('dd', {}, `${order.quantity} × ${VEHICLE_TYPE[order.vehicleType] ?? order.vehicleType}`),
        h('dt', {}, 'Plazo'),
        h('dd', { class: overdue ? 'overdue' : '' }, `${when(order.dueAt)}${overdue ? ' (con retraso)' : ''}`),
        h('dt', {}, 'Técnico'),
        h('dd', {}, order.assigneeId ? (order.assigneeId === this.workflow.technicianId ? 'Tú' : order.assigneeId) : '—'),
      ),
    );
    const actions = h('div', { class: 'actions' });
    for (const action of this.workflow.actionsFor(order)) {
      actions.append(
        h('button', { type: 'button', class: 'primary', onclick: () => void this.start(card, order, action) }, RELOCATION_ACTION[action]),
      );
    }
    card.append(actions);
    return card;
  }

  private async start(card: HTMLElement, order: RelocationOrder, action: RelocationAction): Promise<void> {
    if (action !== 'complete') {
      await this.run(card, order, action, []);
      return;
    }
    await this.notifier.guard(async () => {
      const candidates = await this.workflow.candidates(order);
      const boxes = candidates.map((v) => h('input', { type: 'checkbox', value: v.vehicleId, 'aria-label': v.vehicleId }));
      const form = h(
        'form',
        {
          class: 'inline-form',
          onsubmit: (event: Event) => {
            event.preventDefault();
            void this.run(card, order, action, boxes.filter((b) => b.checked).map((b) => b.value));
          },
        },
        h('label', {}, `¿Qué vehículos has movido? (máximo ${order.quantity})`),
        candidates.length === 0
          ? h('p', { class: 'empty' }, `No hay vehículos disponibles en ${this.zoneName(order.sourceZoneId)}.`)
          : h('div', { class: 'choices' }, ...boxes.map((box) => h('label', { class: 'check' }, box, box.value))),
        h('button', { type: 'submit', class: 'primary' }, 'Completar'),
        h('button', { type: 'button', class: 'secondary', onclick: () => form.remove() }, 'Volver'),
      );
      card.querySelector('.inline-form')?.remove();
      card.append(form);
    });
  }

  private async run(card: HTMLElement, order: RelocationOrder, action: RelocationAction, vehicleIds: string[]): Promise<void> {
    card.querySelectorAll('button').forEach((b) => (b.disabled = true));
    await this.notifier.guard(async () => {
      const updated = await this.workflow.perform(order, action, vehicleIds);
      this.notifier.ok(`Recolocación ${RELOCATION_STATUS[updated.status].toLowerCase()}`);
      card.replaceWith(ACTIVE_RELOCATION_STATUSES.includes(updated.status) ? this.card(updated) : h('span'));
    });
    if (card.isConnected) {
      card.querySelectorAll('button').forEach((b) => (b.disabled = false));
    }
  }

  private zoneName(zoneId: string): string {
    return this.zones.find((z) => z.zoneId === zoneId)?.name ?? zoneId;
  }
}
