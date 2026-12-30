/** Pantallas de acceso: entrar y registrarse. Al abrirse la sesión, el router lleva solo a la pantalla que toque. */
import type { AccessWorkflow } from '../../../application/accessWorkflow';
import { ApiError, UserFacingError } from '../../../application/apiError';
import { emailProblem, fullNameProblem, passwordProblem } from '../../../domain/account';
import { h } from '../dom';
import { allValid, createForm, field, type Field } from '../forms';
import type { Notifier } from '../notifier';
import { links, type ScreenContext } from '../routes';
import './account.css';
import { formAlert, submitFor } from './formFeedback';

export interface AccessScreen {
  access: AccessWorkflow;
  notifier: Notifier;
}

const ACCOUNT_CREATED = 'Tu cuenta ya está creada, pero no se ha podido abrir la sesión. Entra con tu correo y tu contraseña.';

export function loginView({ access, notifier }: AccessScreen, { signal }: ScreenContext): HTMLElement {
  // Los gestores de contraseñas reconocen por `username` el correo que acompaña a una contraseña guardada.
  const email = emailField('login-email', 'username');
  const password = passwordField('login-password', 'current-password');
  const alert = formAlert();
  const logIn = async (form: HTMLFormElement) => {
    alert.clear();
    const credentials = { email: trimmed(email), password: password.control.value };
    const missingPassword = credentials.password === '' ? 'Escribe tu contraseña' : null;
    if (!allValid([[email, emailProblem(credentials.email)], [password, missingPassword]])) {
      return;
    }
    const result = await submitFor({ form, fields: { email, password }, notifier }, () => access.logIn(credentials, { signal }));
    if (result?.kind === 'refused') {
      alert.showError(result.reason);
      // Con otra contraseña puede ir bien; si es la cuenta la que no sirve, no hay nada que corregir aquí.
      (result.reason instanceof ApiError ? password : email).control.focus();
    }
  };
  return h(
    'div',
    { class: 'account' },
    accountForm(logIn, email.element, password.element, alert.element, submitButton('Entrar')),
    h('p', {}, '¿No tienes cuenta? ', h('a', { href: links.register() }, 'Regístrate')),
  );
}

export function registerView({ access, notifier }: AccessScreen, { signal, navigation }: ScreenContext): HTMLElement {
  const fullName = field({ id: 'register-name', label: 'Nombre completo', control: h('input', { type: 'text', autocomplete: 'name' }) });
  const email = emailField('register-email', 'email');
  const password = passwordField('register-password', 'new-password', 'Entre 8 y 128 caracteres');
  const fields = { fullName, email, password };
  const signUp = async (form: HTMLFormElement) => {
    const registration = { fullName: trimmed(fullName), email: trimmed(email), password: password.control.value };
    const valid = allValid([
      [fullName, fullNameProblem(registration.fullName)],
      [email, emailProblem(registration.email)],
      [password, passwordProblem(registration.password)],
    ]);
    if (!valid) {
      return;
    }
    const result = await submitFor({ form, fields, notifier }, () => access.signUp(registration, { signal }));
    if (result?.kind === 'email-taken') {
      email.showError(result.reason.userMessage());
      email.control.focus();
    } else if (result?.kind === 'account-only') {
      notifier.error(result.reason);
      notifier.error(new UserFacingError(ACCOUNT_CREATED));
      // Sustituye al registro: volver atrás llevaría a un formulario que ya no puede salir bien.
      navigation.replaceWith(links.login());
    }
  };
  return h(
    'div',
    { class: 'account' },
    accountForm(signUp, fullName.element, email.element, password.element, submitButton('Crear cuenta')),
    h('p', {}, '¿Ya tienes cuenta? ', h('a', { href: links.login() }, 'Entra')),
  );
}

function emailField(id: string, autocomplete: string): Field {
  const control = h('input', { type: 'email', autocomplete, autocapitalize: 'none', spellcheck: 'false' });
  return field({ id, label: 'Correo', control });
}

function passwordField(id: string, autocomplete: string, hint?: string): Field {
  return field({ id, label: 'Contraseña', control: h('input', { type: 'password', autocomplete }), hint });
}

/** Los servicios recortan el correo y el nombre; la contraseña, no. */
function trimmed({ control }: Field): string {
  return control.value.trim();
}

function submitButton(label: string): HTMLButtonElement {
  return h('button', { type: 'submit', class: 'primary' }, label);
}

function accountForm(onSubmit: (form: HTMLFormElement) => Promise<void>, ...children: HTMLElement[]): HTMLFormElement {
  const form = createForm((sent) => void onSubmit(sent), ...children);
  form.className = 'form';
  return form;
}
