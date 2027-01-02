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
  /** Hay algo de la baja en marcha: mientras tanto no se puede usar lo demás de la pantalla. */
  onBusy(busy: boolean): void;
  /** La baja ha quedado a medias, o ha dejado de estarlo: lo que se enseña ya no corresponde. */
  onPendingChanged(): void;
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
  /** Se está ofreciendo terminar la baja, no empezarla. */
  private finishing = false;

  constructor(private readonly options: ClosurePanelOptions) {
    const { heading, body, progress, alert } = this;
    this.element = h('section', { class: 'closure', 'aria-labelledby': heading.id }, heading, body, progress, alert.element);
  }

  offer(offer: ClosureOffer): void {
    this.finishing = false;
    this.heading.textContent = offer.title;
    replaceChildren(this.body, ...offerBody(offer, () => void this.close()));
  }

  offerToFinish(): void {
    this.finishing = true;
    this.heading.textContent = 'Termina la baja de tu cuenta';
    replaceChildren(this.body, ...finishBody(() => void this.close(), () => void this.abandon()));
  }

  focus(): void {
    this.heading.focus();
  }

  private async close(): Promise<void> {
    const { closure, session, signal } = this.options;
    const done: string[] = [];
    const onStep = (step: ClosureStep) => {
      done.push(STEP_DONE[step]);
      this.progress.textContent = done.join(' ');
    };
    const result = await this.run('Comprobando si puedes darte de baja…', () => closure.close(session, { signal, onStep }));
    if (!signal.aborted) {
      this.finishRun(done.join(' '), result ? explanationOf(result) : []);
    }
  }

  private async abandon(): Promise<void> {
    const { closure, notifier, session, signal } = this.options;
    const checking = 'Comprobando si tu perfil sigue ahí. Tardará unos segundos…';
    const abandoned = await this.run(checking, () => closure.abandon(session.userId, { signal }));
    if (signal.aborted) {
      return;
    }
    if (abandoned) {
      notifier.ok('Has dejado la baja: al comprobarlo, tu perfil seguía ahí.');
    }
    this.finishRun('', abandoned === false ? [h('p', {}, PROFILE_MISSING)] : []);
  }

  private async run<T>(announcement: string, task: () => Promise<T>): Promise<T | undefined> {
    const { notifier, onBusy } = this.options;
    this.alert.clear();
    this.progress.textContent = announcement;
    onBusy(true);
    try {
      // Solo los botones: dentro de lo que se marca como ocupado, los lectores de pantalla callan lo que cambia.
      return await submit({ form: this.body, fields: {}, notifier }, task);
    } finally {
      onBusy(false);
    }
  }

  /** Lo que se ofrece sale siempre de la marca, que también ha podido cambiar en otra pestaña. */
  private finishRun(progress: string, explanation: Child[]): void {
    const { closure, session, onPendingChanged } = this.options;
    this.progress.textContent = progress;
    if (closure.isPending(session.userId) !== this.finishing) {
      onPendingChanged();
    }
    this.alert.show(...explanation);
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
    if (asking) {
      // El foco solo trae a la vista la pregunta: en un móvil, sus botones quedarían bajo la barra de navegación.
      confirmation.scrollIntoView({ block: 'nearest' });
    }
  };
  return [h('p', {}, explanation), start, confirmation];
}

function finishBody(onFinish: () => void, onKeep: () => void): HTMLElement[] {
  return [
    h('p', {}, 'Empezaste a darte de baja y no consta que terminara. Puedes terminarla ahora o, si tu perfil sigue ahí, conservar tu cuenta.'),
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

const PROFILE_MISSING = 'Tu perfil no aparece, así que no se puede dejar la baja: solo queda terminarla.';
const LAST_ADMIN =
  'Esta es la última cuenta administradora activa y no se puede dar de baja. En este intento no se ha borrado nada. ' +
  'Cuando haya otra cuenta administradora, vuelve a intentarlo.';
const LAST_ADMIN_WITHOUT_PROFILE =
  'Tu perfil ya está borrado, pero tu cuenta sigue abierta: es la última cuenta administradora activa y no se puede cerrar. ' +
  'Cuando haya otra cuenta administradora, vuelve a entrar y termina la baja. Mientras tanto puedes usar «Salir».';

function button(kind: 'danger' | 'secondary', label: string, onclick: () => void): HTMLButtonElement {
  return h('button', { type: 'button', class: kind, onclick }, label);
}
