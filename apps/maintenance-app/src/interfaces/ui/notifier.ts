/** Avisos en pantalla; los errores muestran el correlationId para buscar la petición en los logs de los servicios. */
import { ApiError } from '../../application/apiError';
import { h } from './dom';

export class Notifier {
  readonly element = h('div', { class: 'notices', role: 'status', 'aria-live': 'polite' });

  constructor(private readonly onUnauthorized: () => void) {}

  ok(message: string): void {
    this.show(message, 'ok');
  }

  error(error: unknown): void {
    if (error instanceof ApiError) {
      if (error.isUnauthorized()) {
        this.onUnauthorized();
        return;
      }
      this.show(error.userMessage(), 'error', error.correlationId);
      return;
    }
    this.show(error instanceof Error ? error.message : String(error), 'error');
  }

  async guard(task: () => Promise<void>): Promise<void> {
    try {
      await task();
    } catch (error) {
      this.error(error);
    }
  }

  private show(message: string, kind: 'ok' | 'error', correlationId?: string): void {
    const notice = h(
      'div',
      { class: `notice notice-${kind}` },
      h('span', {}, message),
      correlationId ? h('small', {}, `correlationId: ${correlationId}`) : null,
      h('button', { type: 'button', class: 'link', 'aria-label': 'Cerrar', onclick: () => notice.remove() }, '×'),
    );
    this.element.prepend(notice);
    setTimeout(() => notice.remove(), kind === 'ok' ? 4000 : 12000);
  }
}
