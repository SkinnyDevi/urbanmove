/** Pantalla de entrada: el técnico pega su JWT con rol maintenance (provisional hasta que identity, bloque A, tenga login). */
import { InvalidSessionError, sessionFromToken, type Session } from '../../domain/session';
import { h } from './dom';

export function loginView(onLogin: (session: Session) => void, message?: string): HTMLElement {
  const token = h('textarea', { id: 'token', rows: 5, placeholder: 'eyJhbGciOiJIUzI1NiJ9…', spellcheck: false });
  const error = h('p', { class: 'form-error', role: 'alert' }, message ?? '');
  const submit = (event: Event) => {
    event.preventDefault();
    try {
      onLogin(sessionFromToken(token.value, new Date()));
    } catch (e) {
      error.textContent = e instanceof InvalidSessionError ? e.message : 'Token no válido';
    }
  };
  return h(
    'main',
    { class: 'login' },
    h(
      'form',
      { class: 'card', onsubmit: submit },
      h('h1', {}, 'UrbanMove · Mantenimiento'),
      h('label', { for: 'token' }, 'Token de técnico (JWT)'),
      token,
      error,
      h('button', { type: 'submit', class: 'primary' }, 'Entrar'),
      h(
        'p',
        { class: 'hint' },
        'En local, genera uno con: ',
        h('code', {}, 'python tools/dev-token/make_token.py maintenance usr-tecnico-01'),
      ),
    ),
  );
}
