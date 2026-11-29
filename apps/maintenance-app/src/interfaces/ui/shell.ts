/** Marco de la app: cabecera con el técnico, pestañas y avisos. */
import type { Session } from '../../domain/session';
import { h } from './dom';
import type { Notifier } from './notifier';

export interface Tab {
  id: string;
  label: string;
  view: { element: HTMLElement; refresh(): Promise<void> };
}

export function shell(session: Session, tabs: readonly Tab[], notifier: Notifier, onLogout: () => void): HTMLElement {
  const buttons = tabs.map((tab) =>
    h('button', { type: 'button', role: 'tab', id: `tab-${tab.id}`, onclick: () => show(tab) }, tab.label),
  );
  const content = h('div', { class: 'content' });
  const show = (tab: Tab) => {
    buttons.forEach((b) => b.setAttribute('aria-selected', String(b.id === `tab-${tab.id}`)));
    content.replaceChildren(tab.view.element);
    void tab.view.refresh();
  };
  const root = h(
    'div',
    { class: 'app' },
    h(
      'header',
      { class: 'topbar' },
      h('h1', {}, 'UrbanMove · Mantenimiento'),
      h('span', { class: 'who' }, session.technicianId),
      h('button', { type: 'button', class: 'link', onclick: onLogout }, 'Salir'),
    ),
    h('nav', { class: 'tabs', role: 'tablist' }, ...buttons),
    notifier.element,
    content,
  );
  if (tabs.length > 0) {
    show(tabs[0]);
  }
  return root;
}
