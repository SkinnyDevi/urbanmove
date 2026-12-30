/** Pantalla del perfil: esperar a que exista, verlo, editarlo y darse de baja, o terminar una baja que quedó a medias. */
import type { ClosureWorkflow } from '../../../application/closureWorkflow';
import type { ProfileFinder, ProfileLookup } from '../../../application/profileFinder';
import type { ProfileWorkflow } from '../../../application/profileWorkflow';
import type { ZoneDirectory } from '../../../application/zoneDirectory';
import { h, replaceChildren } from '../dom';
import { loadable } from '../loading';
import type { Notifier } from '../notifier';
import type { SignedInContext } from '../routes';
import './account.css';
import { ClosurePanel, type ClosureOffer } from './closurePanel';
import { profileForm } from './profileForm';

export interface ProfileScreenParts {
  finder: ProfileFinder;
  workflow: ProfileWorkflow;
  closure: ClosureWorkflow;
  zones: ZoneDirectory;
  notifier: Notifier;
}

const LEAVE: ClosureOffer = {
  title: 'Dar de baja la cuenta',
  explanation: 'Se borran tus datos personales y dejas de poder entrar con esta cuenta.',
  action: 'Darme de baja',
};
const FINISH_LEAVING: ClosureOffer = {
  title: '¿Te estabas dando de baja?',
  explanation: 'Si empezaste la baja y no llegó a terminar, puedes terminarla desde aquí.',
  action: 'Terminar la baja',
};
const MISSING =
  'Tu perfil todavía no aparece. Si te acabas de registrar, puede tardar un poco más de lo normal: vuelve a intentarlo en un momento.';

export class ProfileScreen {
  readonly element = h('div', { class: 'account', tabindex: -1 });
  /** Anuncia la espera por un perfil recién creado y en qué ha quedado. */
  private readonly status = h('p', { role: 'status' });
  /** Todo menos la baja. Deshabilitarlo entero no se mezcla con el bloqueo del formulario mientras se envía. */
  private readonly rest = h('fieldset', { role: 'presentation' });
  private readonly closure: ClosurePanel;

  constructor(
    private readonly parts: ProfileScreenParts,
    private readonly context: SignedInContext,
  ) {
    const { closure, notifier } = parts;
    const { session, signal } = context;
    this.closure = new ClosurePanel({
      closure,
      notifier,
      session,
      signal,
      onBusy: (busy) => {
        this.rest.disabled = busy;
      },
      onPendingChanged: () => this.paint().focus(),
    });
    this.paint();
  }

  /** Con una baja a medias, lo demás de la pantalla no sirve. Devuelve adónde va el foco si se repinta. */
  private paint(): { focus(): void } {
    if (this.parts.closure.isPending(this.context.session.userId)) {
      this.closure.offerToFinish();
      replaceChildren(this.element, this.closure.element);
      return this.closure;
    }
    const content = loadable({ load: () => this.lookUp(), render: (found) => this.contentOf(found), signal: this.context.signal });
    replaceChildren(this.element, this.status, content);
    return this.element;
  }

  private async lookUp(): Promise<ProfileLookup> {
    const onPreparing = () => {
      this.status.textContent = 'Preparando tu perfil. Puede tardar unos segundos.';
    };
    this.status.textContent = '';
    try {
      return await this.parts.finder.find({ signal: this.context.signal, onPreparing });
    } catch (error) {
      this.status.textContent = '';
      throw error;
    }
  }

  private contentOf(found: ProfileLookup): HTMLElement {
    const hasWaited = this.status.textContent !== '';
    if (found.kind === 'missing') {
      this.status.textContent = MISSING;
      // El botón que se acaba de pulsar desaparece, así que el foco pasa a la pantalla.
      replaceChildren(this.rest, retryButton(() => this.paint().focus()));
      this.closure.offer(FINISH_LEAVING);
    } else {
      this.status.textContent = hasWaited ? 'Tu perfil ya está listo.' : '';
      const { workflow, zones, notifier } = this.parts;
      replaceChildren(this.rest, profileForm({ profile: found.profile, workflow, zones, notifier, signal: this.context.signal }));
      this.closure.offer(LEAVE);
    }
    return h('div', { class: 'account' }, this.rest, this.closure.element);
  }
}

function retryButton(onRetry: () => void): HTMLButtonElement {
  return h('button', { type: 'button', class: 'secondary', onclick: onRetry }, 'Volver a intentarlo');
}
