/**
 * Construcción del DOM sin HTML: el contenido va siempre en nodos de texto. De los atributos impide los que ejecutan código
 * o sacan a la persona de la app: `on*` solo admite funciones, `href` solo enlaces internos, y `srcdoc` y `style` están
 * prohibidos (la CSP bloquea los estilos en línea). No mira los demás, como `src` o `action`: ahí no van datos de fuera.
 */
export type Child = Node | string | number | null | undefined | false;

/** Enlace a otra pantalla: todas las direcciones de la app van tras la `#`. */
export type Link = `#${string}`;

type Handler = (event: Event) => void;

export type Props = Record<string, string | number | boolean | undefined | Handler> & {
  [event: `on${string}`]: Handler | undefined;
  href?: Link;
  style?: never;
  srcdoc?: never;
};

const FORBIDDEN = ['style', 'srcdoc'];

export function h<K extends keyof HTMLElementTagNameMap>(tag: K, props: Props = {}, ...children: Child[]): HTMLElementTagNameMap[K] {
  const element = document.createElement(tag);
  for (const [name, value] of Object.entries(props)) {
    if (value === undefined) {
      continue;
    }
    assertAllowed(name.toLowerCase(), value);
    if (typeof value === 'function') {
      element.addEventListener(name.replace(/^on/i, '').toLowerCase(), value);
    } else if (value !== false) {
      element.setAttribute(name, value === true ? '' : String(value));
    }
  }
  append(element, children);
  return element;
}

/** Los tipos ya lo impiden, salvo que el valor llegue de un `any` o de una conversión. */
function assertAllowed(name: string, value: Props[string]): void {
  const isHandler = typeof value === 'function';
  const isExternalLink = name === 'href' && !String(value).startsWith('#');
  if (name.startsWith('on') !== isHandler || isExternalLink || FORBIDDEN.includes(name)) {
    throw new TypeError(`Attribute not allowed: ${name}`);
  }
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
