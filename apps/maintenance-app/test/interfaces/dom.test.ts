/** El HTML que llega de un servicio se muestra como texto, nunca se interpreta. */
import { describe, expect, it } from 'vitest';
import { h } from '../../src/interfaces/ui/dom';

describe('dom', () => {
  it('renders text from the services as text', () => {
    const element = h('p', {}, '<img src=x onerror=alert(1)>');

    expect(element.querySelector('img')).toBeNull();
    expect(element.textContent).toBe('<img src=x onerror=alert(1)>');
  });

  it('wires event handlers and boolean attributes', () => {
    let clicks = 0;
    const button = h('button', { type: 'button', disabled: false, hidden: true, onclick: () => clicks++ }, 'Ok');

    button.click();

    expect(clicks).toBe(1);
    expect(button.hasAttribute('disabled')).toBe(false);
    expect(button.hidden).toBe(true);
  });
});
