/** Pantalla del perfil: esperar a que exista, verlo, editarlo y darse de baja, o terminar una baja que quedó a medias. */
import type { ClosureWorkflow } from '../../../application/closureWorkflow';
import type { ProfileLookup, ProfileWorkflow } from '../../../application/profileWorkflow';
import type { ZoneDirectory } from '../../../application/zoneDirectory';
import { h, replaceChildren } from '../dom';
import { loadable } from '../loading';
import type { Notifier } from '../notifier';
import type { SignedInContext } from '../routes';
import './account.css';
import { ClosurePanel, type ClosureOffer } from './closurePanel';
import { profileForm } from './profileForm';

export interface ProfileScreenParts {
  profiles: ProfileWorkflow;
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
  explanation: 'Si empezaste la baja y no llegó a terminar, tu perfil ya está borrado y solo falta cerrar la cuenta.',
  action: 'Terminar la baja',
};
const MISSING =
  'Tu perfil todavía no aparece. Si te acabas de registrar, puede tardar un poco más de lo normal: vuelve a intentarlo en un momento.';

export class ProfileScreen {
  readonly element = h('div', { class: 'account', tabindex: -1 });
  /** Anuncia la espera por un perfil recién creado y en qué ha quedado. */
  private readonly status = h('p', { role: 'status' });

  constructor(
    private readonly parts: ProfileScreenParts,
    private readonly context: SignedInContext,
  ) {
    if (parts.closure.isPending(context.session.userId)) {
      replaceChildren(this.element, this.closureWith(LEAVE));
    } else {
      this.showProfile();
    }
  }

  private showProfile(): void {
    const { signal } = this.context;
    const content = loadable({ load: () => this.lookUp(), render: (found) => this.contentOf(found), signal });
    replaceChildren(this.element, this.status, content);
  }

  private async lookUp(): Promise<ProfileLookup> {
    const onPreparing = () => {
      this.status.textContent = 'Preparando tu perfil. Puede tardar unos segundos.';
    };
    this.status.textContent = '';
    try {
      return await this.parts.profiles.load({ signal: this.context.signal, onPreparing });
    } catch (error) {
      this.status.textContent = '';
      throw error;
    }
  }

  private contentOf(found: ProfileLookup): HTMLElement {
    if (found.kind === 'missing') {
      this.status.textContent = MISSING;
      return h('div', { class: 'account' }, h('div', {}, retryButton(() => this.reload())), this.closureWith(FINISH_LEAVING));
    }
    const hasWaited = this.status.textContent !== '';
    this.status.textContent = hasWaited ? 'Tu perfil ya está listo.' : '';
    const { profiles: workflow, zones, notifier } = this.parts;
    const form = profileForm({ profile: found.profile, workflow, zones, notifier, signal: this.context.signal });
    return h('div', { class: 'account' }, form, this.closureWith(LEAVE));
  }

  /** El botón que se acaba de pulsar desaparece, así que el foco pasa a la pantalla. */
  private reload(): void {
    this.showProfile();
    this.element.focus();
  }

  private closureWith(offer: ClosureOffer): HTMLElement {
    const { closure, notifier } = this.parts;
    const panel = new ClosurePanel({
      closure,
      notifier,
      session: this.context.session,
      signal: this.context.signal,
      offer,
      onHalfDone: () => replaceChildren(this.element, panel.element),
      onKept: () => this.reload(),
    });
    return panel.element;
  }
}

function retryButton(onRetry: () => void): HTMLButtonElement {
  return h('button', { type: 'button', class: 'secondary', onclick: onRetry }, 'Volver a intentarlo');
}
