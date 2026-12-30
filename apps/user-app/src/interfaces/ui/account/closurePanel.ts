/** Apartado de la baja: la ofrece pidiendo confirmación o, si se quedó a medias, deja terminarla. */
import type { ClosureResult, ClosureStep, ClosureWorkflow } from '../../../application/closureWorkflow';
import type { Session } from '../../../domain/session';
import { h, replaceChildren, type Child } from '../dom';
import { submit } from '../forms';
import { supportCode, type Notifier } from '../notifier';
import { links } from '../routes';
import { formAlert } from './formAlert';

export interface ClosureOffer {
  title: string;
  explanation: string;
  action: string;
}

export interface ClosurePanelOptions {
  closure: ClosureWorkflow;
  notifier: Notifier;
  session: Session;
  signal: AbortSignal;
  /** Cómo se ofrece la baja mientras no esté empezada. */
  offer: ClosureOffer;
  /** La baja ha empezado y no ha terminado: lo demás de la pantalla ya no sirve. */
  onHalfDone(): void;
  /** La persona se queda y su perfil sigue como estaba. */
  onKept(): void;
}

const STEP_DONE: Record<ClosureStep, string> = {
  'reservation-cancelled': 'Reserva cancelada.',
  'profile-erased': 'Perfil borrado.',
};

export class ClosurePanel {
  readonly element: HTMLElement;
  private readonly heading = h('h2', { id: 'closure-title', tabindex: -1 });
  private readonly body = h('div', { class: 'closure-body' });
  private readonly progress = h('p', { class: 'hint', role: 'status' });
  private readonly alert = formAlert();
  /** Ya se ha confirmado la baja y solo se ofrece terminarla. */
  private finishing = false;

  constructor(private readonly options: ClosurePanelOptions) {
    const { heading, body, progress, alert } = this;
    this.element = h('section', { class: 'closure', 'aria-labelledby': heading.id }, heading, body, progress, alert.element);
    if (this.isHalfDone()) {
      this.offerToFinish();
    } else {
      heading.textContent = options.offer.title;
      replaceChildren(body, ...offerBody(options.offer, () => void this.close()));
    }
  }

  private async close(): Promise<void> {
    const { closure, session, signal } = this.options;
    const done: string[] = [];
    const onStep = (step: ClosureStep) => {
      done.push(STEP_DONE[step]);
      this.progress.textContent = done.join(' ');
    };
    this.progress.textContent = 'Comprobando si puedes darte de baja…';
    const result = await this.send(() => closure.close(session, { signal, onStep }));
    if (signal.aborted) {
      return;
    }
    this.progress.textContent = done.join(' ');
    if (this.isHalfDone() && !this.finishing) {
      this.offerToFinish();
      this.options.onHalfDone();
      this.heading.focus();
    }
    this.alert.show(...(result ? explanationOf(result) : []));
  }

  private async abandon(): Promise<void> {
    const { closure, notifier, session, signal } = this.options;
    this.progress.textContent = 'Comprobando si tu perfil sigue ahí. Tardará unos segundos…';
    const abandoned = await this.send(() => closure.abandon(session.userId, { signal }));
    this.progress.textContent = '';
    if (abandoned) {
      notifier.ok('Has dejado la baja: al comprobarlo, tu perfil seguía ahí.');
      this.options.onKept();
    } else if (abandoned === false) {
      this.alert.show(h('p', {}, 'Tu perfil no aparece, así que no se puede dejar la baja: solo queda terminarla.'));
    }
  }

  private isHalfDone(): boolean {
    return this.options.closure.isPending(this.options.session.userId);
  }

  private offerToFinish(): void {
    this.finishing = true;
    this.heading.textContent = 'Termina la baja de tu cuenta';
    replaceChildren(this.body, ...finishBody(() => void this.close(), () => void this.abandon()));
  }

  private send<T>(task: () => Promise<T>): Promise<T | undefined> {
    this.alert.clear();
    return submit({ form: this.element, fields: {}, notifier: this.options.notifier }, task);
  }
}

/** Dos pasos: el primer botón solo enseña la pregunta, y el foco va a ella para que pulsar Intro otra vez no confirme nada. */
function offerBody({ explanation, action }: ClosureOffer, onConfirm: () => void): HTMLElement[] {
  const question = h(
    'p',
    { tabindex: -1 },
    '¿Seguro que quieres darte de baja? Se borrará tu perfil y no se puede deshacer. Si tienes una reserva activa, se cancelará.',
  );
  const confirm = button('danger', 'Sí, dar de baja mi cuenta', onConfirm);
  const back = button('secondary', 'No, volver', () => ask(false));
  const confirmation = h('div', { hidden: true }, question, h('div', { class: 'actions' }, confirm, back));
  const start = button('danger', action, () => ask(true));
  const ask = (asking: boolean) => {
    confirmation.hidden = !asking;
    start.hidden = asking;
    (asking ? question : start).focus();
  };
  return [h('p', {}, explanation), start, confirmation];
}

function finishBody(onFinish: () => void, onKeep: () => void): HTMLElement[] {
  return [
    h('p', {}, 'Empezaste a darte de baja y no llegó a terminar. Puedes acabar ahora o en otro momento: al volver a entrar llegarás aquí.'),
    h('div', { class: 'actions' }, button('danger', 'Terminar la baja', onFinish), button('secondary', 'Conservar mi cuenta', onKeep)),
  ];
}

function explanationOf(result: ClosureResult): Child[] {
  switch (result.kind) {
    case 'closed':
      return [];
    case 'riding':
      return [h('p', {}, 'Tienes un viaje en curso. Termínalo antes de darte de baja.'), h('a', { href: links.ride() }, 'Ir a mi viaje')];
    case 'last-admin':
      return [
        h('p', {}, result.profileErased ? LAST_ADMIN_WITHOUT_PROFILE : LAST_ADMIN),
        supportCode(result.correlationId),
      ];
  }
}

const LAST_ADMIN =
  'Esta es la última cuenta administradora activa y no se puede dar de baja. En este intento no se ha borrado nada. ' +
  'Cuando haya otra cuenta administradora, vuelve a intentarlo.';
const LAST_ADMIN_WITHOUT_PROFILE =
  'Tu perfil ya está borrado, pero tu cuenta sigue abierta: es la última cuenta administradora activa y no se puede cerrar. ' +
  'Cuando haya otra cuenta administradora, vuelve a entrar y termina la baja. Mientras tanto puedes usar «Salir».';

function button(kind: 'danger' | 'secondary', label: string, onclick: () => void): HTMLButtonElement {
  return h('button', { type: 'button', class: kind, onclick }, label);
}
