/** Pantalla de entrada: correo y contraseña del técnico, y dentro del formulario el motivo si no se puede entrar. */
import type { LoginResult, LoginWorkflow } from '../../application/loginWorkflow';
import type { Session } from '../../domain/session';
import { h, replaceChildren } from './dom';

type RejectedLogin = Exclude<LoginResult, { kind: 'signed-in' }>;

interface LoginControls {
  email: HTMLInputElement;
  password: HTMLInputElement;
  alert: HTMLElement;
  button: HTMLButtonElement;
}

const MESSAGES: Record<RejectedLogin['reason'], string> = {
  'invalid-credentials': 'Correo o contraseña incorrectos',
  'no-access': 'Esta cuenta no tiene acceso a mantenimiento',
  'invalid-request': 'Revisa el correo y la contraseña',
  unavailable: 'No se ha podido entrar. Vuelve a intentarlo',
};

export function loginView(workflow: Pick<LoginWorkflow, 'logIn'>, onLogin: (session: Session) => void, message?: string): HTMLElement {
  const email = h('input', { id: 'login-email', type: 'email', autocomplete: 'username', required: true });
  const password = h('input', { id: 'login-password', type: 'password', autocomplete: 'current-password', required: true });
  const alert = h('div', { class: 'form-error', role: 'alert' }, message);
  const button = h('button', { type: 'submit', class: 'primary' }, 'Entrar');
  const logIn = async () => {
    replaceChildren(alert);
    const result = await whileDisabled(button, () => workflow.logIn({ email: email.value, password: password.value }));
    if (result.kind === 'signed-in') {
      onLogin(result.session);
      return;
    }
    replaceChildren(alert, MESSAGES[result.reason], correlationNote(result));
    if (result.reason === 'invalid-credentials') {
      password.focus();
    }
  };
  return h('main', { class: 'login' }, loginForm({ email, password, alert, button }, () => void logIn()));
}

/** Los campos van sin `name` y el formulario con POST: si fallase el JavaScript, la contraseña no acabaría en la URL. */
function loginForm({ email, password, alert, button }: LoginControls, onSubmit: () => void): HTMLFormElement {
  const submit = (event: Event) => {
    event.preventDefault();
    if (!button.disabled) {
      onSubmit();
    }
  };
  return h(
    'form',
    { class: 'card', method: 'post', onsubmit: submit },
    h('h1', {}, 'UrbanMove · Mantenimiento'),
    h('label', { for: email.id }, 'Correo'),
    email,
    h('label', { for: password.id }, 'Contraseña'),
    password,
    alert,
    button,
  );
}

/** Al desactivar un botón el navegador le quita el foco: se le devuelve, salvo que la persona ya esté en otro sitio. */
async function whileDisabled<T>(button: HTMLButtonElement, task: () => Promise<T>): Promise<T> {
  const hadFocus = document.activeElement === button;
  button.disabled = true;
  try {
    return await task();
  } finally {
    button.disabled = false;
    if (hadFocus && document.activeElement === document.body) {
      button.focus();
    }
  }
}

function correlationNote(result: RejectedLogin): HTMLElement | null {
  return result.kind === 'failed' && result.correlationId ? h('small', {}, `correlationId: ${result.correlationId}`) : null;
}
