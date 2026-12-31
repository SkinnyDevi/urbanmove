/** Piezas de la interfaz: DOM seguro, avisos, campos accesibles, bloqueo durante un envío y formatos. */
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError, CancelledError, UserFacingError } from '../../src/application/apiError';
import { h, replaceChildren, select, type Props } from '../../src/interfaces/ui/dom';
import { allValid, createForm, field, submit, whileBusy } from '../../src/interfaces/ui/forms';
import { duration, money, stopwatch, when } from '../../src/interfaces/ui/labels';
import { Notifier } from '../../src/interfaces/ui/notifier';
import { ManualTime } from '../doubles';
import { CORRELATION_ID } from '../fixtures';

afterEach(() => document.body.replaceChildren());

describe('dom', () => {
  it('renders text from the services as text', () => {
    const element = h('p', {}, '<img src=x onerror=alert(1)>');

    expect(element.querySelector('img')).toBeNull();
    expect(element.textContent).toBe('<img src=x onerror=alert(1)>');
  });

  it('wires event handlers and boolean attributes, and skips empty children', () => {
    let clicks = 0;
    const button = h('button', { type: 'button', disabled: false, hidden: true, onclick: () => clicks++ }, 'Ok', null, false, 3);

    button.click();

    expect(clicks).toBe(1);
    expect(button.hasAttribute('disabled')).toBe(false);
    expect(button.hidden).toBe(true);
    expect(button.textContent).toBe('Ok3');
  });

  it('replaces the content and builds a select with its selected option', () => {
    const list = h('div', {}, 'old');
    replaceChildren(list, 'new', null);

    expect(list.textContent).toBe('new');
    expect(select([{ value: 'a', label: 'A' }, { value: 'b', label: 'B' }], 'b').value).toBe('b');
  });
});

describe('what the dom refuses', () => {
  /** Como si el valor viniera de un `any` o de datos sin comprobar: los tipos no lo habrían parado. */
  const build = (props: Record<string, unknown>) => () => h('a', props as Props);

  it.each([
    ['an event handler as text', { onclick: 'alert(1)' }],
    ['the same in capitals', { ONCLICK: 'alert(1)' }],
    ['a function that is not an event', { title: () => undefined }],
    ['a document inside an attribute', { srcdoc: '<script>alert(1)</script>' }],
    ['inline styles, which the CSP would block', { style: 'color: red' }],
    ['a link that runs code', { href: 'javascript:alert(1)' }],
    ['a link to another site', { href: 'https://example.com' }],
    ['a link to another page', { href: '/entrar' }],
  ])('%s', (_name, props) => {
    expect(build(props)).toThrow(TypeError);
  });

  it('but accepts internal links and handlers that are not there', () => {
    expect(h('a', { href: '#/perfil', onclick: undefined }).getAttribute('href')).toBe('#/perfil');
  });

  it('the types say so too', () => {
    // @ts-expect-error un manejador en texto
    expect(() => h('a', { onclick: 'alert(1)' })).toThrow();
    // @ts-expect-error un enlace externo
    expect(() => h('a', { href: 'https://example.com' })).toThrow();
  });
});

describe('notifier', () => {
  function setUp() {
    const time = new ManualTime();
    const notifier = new Notifier(time);
    document.body.append(notifier.element);
    return { time, notifier, text: () => notifier.element.textContent };
  }

  it('announces to screen readers only the new notice, and not the whole list again', () => {
    const { element } = setUp().notifier;

    expect(element.getAttribute('aria-live')).toBe('polite');
    expect(element.getAttribute('aria-atomic')).toBe('false');
  });

  it('shows an error in Spanish with its correlationId, without the technical detail', () => {
    const { notifier, text } = setUp();

    notifier.error(
      new ApiError({ status: 409, problem: { kind: 'vehicle-not-available' }, correlationId: CORRELATION_ID, detail: 'is RESERVED' }),
    );

    expect(text()).toContain('Ese vehículo ya no está disponible');
    expect(text()).toContain(CORRELATION_ID);
    expect(text()).not.toContain('RESERVED');
  });

  it('ignores cancellations and the 401 that closes the session', async () => {
    const { notifier, text } = setUp();

    await notifier.guard(() => Promise.reject(new CancelledError()));
    notifier.error(new ApiError({ status: 401, problem: { kind: 'unauthorized' }, correlationId: 'c', closedSession: true }));

    expect(text()).toBe('');
  });

  it('leaves an unexpected error in the console, besides the notice', () => {
    const { notifier, text } = setUp();
    const logged = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    const bug = new TypeError('x is undefined');

    notifier.error(bug);

    expect(text()).toContain('Ha ocurrido un error inesperado.');
    expect(logged).toHaveBeenCalledWith(bug);
    logged.mockRestore();
  });

  it('guards a task by showing its error', async () => {
    const { notifier, text } = setUp();

    await notifier.guard(() => Promise.reject(new UserFacingError('Elige una zona')));

    expect(text()).toContain('Elige una zona');
  });

  it('a success goes away by itself; an error stays until it is closed, so that its code can be copied', async () => {
    const { notifier, time, text } = setUp();
    notifier.ok('Hecho');
    notifier.error(new UserFacingError('Fallo'));

    await time.advance(3_600_000);
    expect(text()).toContain('Fallo');
    expect(text()).not.toContain('Hecho');
    const close = notifier.element.querySelector('button');
    expect(close?.getAttribute('aria-label')).toBe('Cerrar aviso');
    close?.click();

    expect(notifier.element.children).toHaveLength(0);
    expect(time.pendingTasks()).toBe(0);
  });

  it('a notice closed by hand no longer counts towards the limit', () => {
    const { notifier } = setUp();
    ['a', 'b', 'c'].forEach((message) => notifier.error(new UserFacingError(message)));
    notifier.element.querySelector('button')?.click();
    notifier.element.querySelector('button')?.click();

    ['d', 'e'].forEach((message) => notifier.error(new UserFacingError(message)));

    expect([...notifier.element.querySelectorAll('span')].map((notice) => notice.textContent)).toEqual(['e', 'd', 'a']);
  });

  it('a new notice is in sight even if the user had scrolled down the others', () => {
    const { notifier } = setUp();
    notifier.error(new UserFacingError('a'));
    notifier.element.scrollTop = 200;

    notifier.error(new UserFacingError('b'));

    expect(notifier.element.scrollTop).toBe(0);
  });

  it('can be cleared, leaving neither notices nor timers', () => {
    const { notifier, time, text } = setUp();
    notifier.ok('Hecho');
    notifier.error(new UserFacingError('Fallo'));

    notifier.clear();

    expect(text()).toBe('');
    expect(time.pendingTasks()).toBe(0);
  });

  describe('closing a notice with the keyboard', () => {
    /** Tres avisos (el más nuevo, arriba) y a quién se avisa cuando ya no queda ninguno al que pasar el foco. */
    function threeNotices() {
      const { notifier } = setUp();
      const heading = h('h1', { tabindex: -1 }, 'Historial');
      document.body.append(heading);
      notifier.onFocusLost = () => heading.focus();
      ['a', 'b', 'c'].forEach((message) => notifier.error(new UserFacingError(message)));
      const buttonOf = (message: string) =>
        [...notifier.element.children].find((notice) => notice.textContent?.includes(message))?.querySelector('button') ?? null;
      const close = (message: string) => {
        buttonOf(message)?.focus();
        buttonOf(message)?.click();
      };
      return { notifier, heading, buttonOf, close };
    }

    it('takes the focus to the next one, to the previous one if it was the last, and in the end to the screen', () => {
      const { heading, buttonOf, close } = threeNotices();

      close('b');
      expect(document.activeElement).toBe(buttonOf('a'));
      close('a');
      expect(document.activeElement).toBe(buttonOf('c'));
      close('c');

      expect(document.activeElement).toBe(heading);
    });

    it('does not take the focus from another place when a notice goes away', () => {
      const { notifier } = threeNotices();
      const input = h('input', {});
      document.body.append(input);
      input.focus();

      notifier.clear();

      expect(document.activeElement).toBe(input);
    });
  });

  it('shows at most three notices, removing the oldest', () => {
    const { notifier, time } = setUp();
    notifier.ok('primero');
    ['segundo', 'tercero', 'cuarto'].forEach((message) => notifier.error(new UserFacingError(message)));

    expect([...notifier.element.querySelectorAll('span')].map((notice) => notice.textContent)).toEqual(['cuarto', 'tercero', 'segundo']);
    expect(time.pendingTasks()).toBe(0);
  });
});

describe('form field', () => {
  it('ties the label, the hint and the error to its control', () => {
    const control = h('input', { type: 'email' });
    const email = field({ id: 'email', label: 'Correo', control, hint: 'El de tu cuenta' });
    document.body.append(email.element);

    expect(email.element.querySelector('label')?.htmlFor).toBe('email');
    expect(control.getAttribute('aria-describedby')).toBe('email-hint');
    expect(control.getAttribute('aria-invalid')).toBe('false');

    email.showError('Escribe un correo válido');
    expect(control.getAttribute('aria-invalid')).toBe('true');
    expect(control.getAttribute('aria-describedby')).toBe('email-hint email-error');
    expect(document.getElementById('email-error')).toMatchObject({ textContent: 'Escribe un correo válido', hidden: false });

    email.showError(null);
    expect(control.getAttribute('aria-invalid')).toBe('false');
    expect(document.getElementById('email-error')?.hidden).toBe(true);
  });

  it('shows all the errors together and moves the focus to the first one', () => {
    const [name, email, password] = ['name', 'email', 'password'].map((id) => field({ id, label: id, control: h('input', {}) }));
    document.body.append(name.element, email.element, password.element);

    expect(allValid([[name, null], [email, 'mal'], [password, 'corta']])).toBe(false);
    expect(document.activeElement).toBe(email.control);
    expect(password.element.textContent).toContain('corta');
    expect(allValid([[name, null], [email, null], [password, null]])).toBe(true);
  });
});

describe('checkbox field', () => {
  it('is ticked by pressing its label, and has its hint and its error like any other field', () => {
    const control = h('input', { type: 'checkbox' });
    const terms = field({ id: 'notify', label: 'Recibir avisos', control, hint: 'Sobre tus viajes' });
    document.body.append(terms.element);

    terms.element.querySelector('label')?.click();
    terms.showError('Marca la casilla');

    expect(control.checked).toBe(true);
    expect(control.getAttribute('aria-describedby')).toBe('notify-hint notify-error');
  });

  it('goes in the same line as its label, which other controls have above', () => {
    const inLine = (type: string) =>
      field({ id: 'a', label: 'A', control: h('input', { type }) }).element.querySelector('.check > input + label') !== null;

    expect([inLine('checkbox'), inLine('text')]).toEqual([true, false]);
  });
});

describe('sending a form', () => {
  const rejection = (...names: string[]) =>
    new ApiError({
      status: 400,
      problem: { kind: 'validation', errors: names.map((name) => ({ field: name, message: 'must not be blank' })) },
      correlationId: CORRELATION_ID,
    });

  function registration() {
    const [email, password] = ['email', 'password'].map((id) => field({ id, label: id, control: h('input', {}) }));
    const form = h('form', {}, email.element, password.element, h('button', { type: 'submit' }, 'Enviar'));
    const notified: unknown[] = [];
    document.body.append(form);
    form.querySelector('button')?.focus();
    const notifier = { error: (error: unknown) => void notified.push(error), clear: () => void notified.splice(0) };
    const send = <T>(task: () => Promise<T>) => submit({ form, fields: { email, password }, notifier }, task);
    return { form, email, password, notified, send };
  }

  it('gives back the answer, and nothing if it fails or is already being sent', async () => {
    const { send } = registration();

    const first = send(async () => 'account');
    const doubleClick = send(async () => 'another account');

    await expect(first).resolves.toBe('account');
    await expect(doubleClick).resolves.toBeUndefined();
    await expect(send(() => Promise.reject(new CancelledError()))).resolves.toBeUndefined();
  });

  it('takes the errors of the service to their fields, in Spanish, and the focus to the first of them', async () => {
    const { email, password, notified, send } = registration();

    await send(() => Promise.reject(rejection('password', 'email')));

    for (const { element, control } of [email, password]) {
      expect(element.textContent).toContain('El servicio no ha aceptado este dato');
      expect(element.textContent).not.toContain('must not be blank');
      expect(control.getAttribute('aria-invalid')).toBe('true');
    }
    expect(document.activeElement).toBe(email.control);
    expect(notified).toEqual([]);
  });

  it('also announces the rejection when some of the fields are not in the form', async () => {
    const { email, notified, send } = registration();
    const error = rejection('email', 'fullName');

    await send(() => Promise.reject(error));

    expect(email.control.getAttribute('aria-invalid')).toBe('true');
    expect(notified).toEqual([error]);
  });

  it.each([rejection(), ApiError.network('c', 'timeout'), new CancelledError(), new TypeError('bug')])(
    'leaves to the notifier any error without fields (%s)',
    async (error) => {
      const { notified, send } = registration();

      await send(() => Promise.reject(error));

      expect(notified).toEqual([error]);
    },
  );

  it('sending again clears the errors of the previous attempt, in the fields and in the notices', async () => {
    const { email, notified, send } = registration();
    await send(() => Promise.reject(rejection('email', 'fullName')));
    expect(notified).toHaveLength(1);

    await send(async () => undefined);

    expect(email.control.getAttribute('aria-invalid')).toBe('false');
    expect(notified).toEqual([]);
  });

  it('blocks the form meanwhile, so it cannot be sent twice', async () => {
    const { form, send } = registration();
    let sent = 0;
    let finish: () => void = () => undefined;
    const task = () => (sent++, new Promise<void>((resolve) => (finish = resolve)));

    const first = send(task);
    await send(task);
    expect([sent, form.querySelector('button')?.disabled]).toEqual([1, true]);
    finish();
    await first;

    expect(form.querySelector('button')?.disabled).toBe(false);
  });

  it('a rejected part of a value goes to the field of that value, unless it has its own', async () => {
    const [location, zone, zoneCode] = ['location', 'zone', 'zone-code'].map((id) => field({ id, label: id, control: h('input', {}) }));
    const notified: unknown[] = [];
    const form = h('form', {}, location.element, zone.element, zoneCode.element);
    const notifier = { error: (error: unknown) => void notified.push(error), clear: () => undefined };
    document.body.append(form);

    await submit({ form, fields: { location, zone, 'zone.code': zoneCode }, notifier }, () =>
      Promise.reject(rejection('location.lat', 'location.lon', 'zone.code')),
    );

    expect([location, zone, zoneCode].map(({ control }) => control.getAttribute('aria-invalid'))).toEqual(['true', 'false', 'true']);
    expect(notified).toEqual([]);
  });

  it('a form never reloads the page, even if what it does fails', () => {
    const sent: HTMLFormElement[] = [];
    const form = createForm((element) => void sent.push(element), h('button', { type: 'submit' }, 'Enviar'));
    const broken = createForm(() => {
      throw new Error('bug');
    });
    document.body.append(form, broken);
    const submitEvent = () => new Event('submit', { cancelable: true });
    const [event, brokenEvent] = [submitEvent(), submitEvent()];
    const reported = (error: ErrorEvent) => error.preventDefault();
    window.addEventListener('error', reported);

    form.dispatchEvent(event);
    broken.dispatchEvent(brokenEvent);
    window.removeEventListener('error', reported);

    expect(sent).toEqual([form]);
    expect(form.noValidate).toBe(true);
    expect([event.defaultPrevented, brokenEvent.defaultPrevented]).toEqual([true, true]);
  });
});

describe('while an action is in progress', () => {
  function formWithButton() {
    const button = h('button', { type: 'submit' }, 'Reservar');
    const locked = h('input', { disabled: true });
    const form = h('form', {}, locked, button);
    document.body.append(form);
    button.focus();
    return { form, button, locked };
  }

  it('the controls are disabled and a second click does nothing', async () => {
    const { form, button, locked } = formWithButton();
    let runs = 0;
    let finish: () => void = () => undefined;
    const task = () => (runs++, new Promise<void>((resolve) => (finish = resolve)));

    const first = whileBusy(form, task);
    await whileBusy(form, task);
    expect([runs, button.disabled, form.getAttribute('aria-busy')]).toEqual([1, true, 'true']);
    finish();
    await first;

    expect([button.disabled, form.hasAttribute('aria-busy')]).toEqual([false, false]);
    expect(locked.disabled).toBe(true);
  });

  it('the controls come back after an error, with the focus where it was', async () => {
    const { form, button } = formWithButton();
    const failing = whileBusy(form, async () => {
      button.blur();
      throw new Error('down');
    });

    await expect(failing).rejects.toThrow('down');
    expect(button.disabled).toBe(false);
    expect(document.activeElement).toBe(button);
  });
});

describe('formats', () => {
  it('dates, or a dash when there is none', () => {
    const noonAndAHalf = new Date(2026, 11, 1, 12, 30);

    expect(when(noonAndAHalf.toISOString())).toBe('01/12/2026, 12:30');
    expect([when(null), when('soon')]).toEqual(['—', '—']);
  });

  it.each([
    [0, '00:00', '0 s'],
    [65.9, '01:05', '1 min 5 s'],
    [1350, '22:30', '22 min 30 s'],
    [3845, '1:04:05', '1 h 4 min'],
    [-3, '00:00', '0 s'],
  ])('%d seconds as %s and as %s', (seconds, clock, text) => {
    expect(stopwatch(seconds)).toBe(clock);
    expect(duration(seconds)).toBe(text);
  });

  it('money in euros', () => {
    expect(money({ amount: 4.9, currency: 'EUR' }).replace(/\s/, ' ')).toBe('4,90 €');
  });
});
