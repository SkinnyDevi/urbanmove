/** Construcción segura del DOM: el texto siempre va como textContent, nunca como HTML (sin riesgo de XSS). */
export type Child = Node | string | number | null | undefined | false;

/** `style` está prohibido: la CSP (`style-src 'self'`) bloquea los estilos en línea. */
export type Props = Record<string, string | number | boolean | undefined | ((event: Event) => void)> & { style?: never };

export function h<K extends keyof HTMLElementTagNameMap>(tag: K, props: Props = {}, ...children: Child[]): HTMLElementTagNameMap[K] {
  const element = document.createElement(tag);
  for (const [name, value] of Object.entries(props)) {
    if (typeof value === 'function') {
      element.addEventListener(name.replace(/^on/, '').toLowerCase(), value);
    } else if (value === true) {
      element.setAttribute(name, '');
    } else if (value !== false && value !== undefined) {
      element.setAttribute(name, String(value));
    }
  }
  append(element, children);
  return element;
}

export function append(parent: Node, children: readonly Child[]): void {
  for (const child of children) {
    if (child === null || child === undefined || child === false) {
      continue;
    }
    parent.appendChild(typeof child === 'object' ? child : document.createTextNode(String(child)));
  }
}

export function replaceChildren(parent: Element, ...children: Child[]): void {
  parent.replaceChildren();
  append(parent, children);
}

export function select(options: readonly { value: string; label: string }[], selected: string, props: Props = {}): HTMLSelectElement {
  return h('select', props, ...options.map((o) => h('option', { value: o.value, selected: o.value === selected }, o.label)));
}
