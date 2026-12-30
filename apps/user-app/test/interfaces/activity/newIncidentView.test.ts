/** Formulario de nueva incidencia: datos, ubicación opcional, envío sin duplicados y errores en su sitio. */
import { afterEach, describe, expect, it } from 'vitest';
import { ApiError, CancelledError } from '../../../src/application/apiError';
import { IdempotentActions } from '../../../src/application/idempotentActions';
import { IncidentWorkflow } from '../../../src/application/incidentWorkflow';
import type { RequestOptions } from '../../../src/application/ports/devicePorts';
import type { FieldError } from '../../../src/application/problem';
import type { Location } from '../../../src/domain/fleet';
import type { Incident, IncidentReport } from '../../../src/domain/incident';
import { NewIncidentView } from '../../../src/interfaces/ui/activity/newIncidentView';
import { Notifier } from '../../../src/interfaces/ui/notifier';
import { ManualTime, sequence, settle } from '../../doubles';
import { CORRELATION_ID, incidents } from '../../fixtures';
import { buttonNamed, deferred, labelsOf, openScreen, press } from './support';

afterEach(() => document.body.replaceChildren());

const HERE: Location = { lat: 28.0725, lon: -15.4514 };
const REPORT = { vehicleId: 'veh-0042', type: 'BREAKDOWN', description: 'No frena.' };

async function open(query = 'vehiculo=veh-0042') {
  const service = deferred<Incident>();
  const device = deferred<Location | null>();
  const sent: Array<{ report: IncidentReport; key: string }> = [];
  const reporter = {
    report: (report: IncidentReport, key: string, options?: RequestOptions) => (sent.push({ report, key }), service.request(options?.signal)),
  };
  const locator = {
    locate: ({ signal }: RequestOptions = {}) => {
      const position = device.request(signal);
      signal?.addEventListener('abort', () => device.requests.at(-1)?.fail(new CancelledError()));
      return position;
    },
  };
  const notifier = new Notifier(new ManualTime());
  const workflow = new IncidentWorkflow(reporter, new IdempotentActions(sequence()));
  const screen = await openScreen((context) => new NewIncidentView({ workflow, locator, notifier }, context).element, { query });
  document.body.prepend(notifier.element);
  const control = <T extends HTMLElement>(name: string) => document.getElementById(`incident-${name}`) as T;
  const form = {
    vehicle: control<HTMLInputElement>('vehicle'),
    type: control<HTMLSelectElement>('type'),
    description: control<HTMLTextAreaElement>('description'),
    location: control<HTMLInputElement>('location'),
    errorOf: (name: string) => control(`${name}-error`).textContent,
  };
  const fill = () => {
    form.type.value = REPORT.type;
    form.description.value = REPORT.description;
  };
  const send = () => press(buttonNamed(screen.element, 'Enviar incidencia'));
  const status = () => screen.element.querySelector('[role="status"]')?.textContent;
  return { ...screen, form, fill, send, sent, answers: service.requests, positions: device.requests, status, notices: notifier.element };
}

describe('vehicle of the incident', () => {
  it('comes from the address', async () => {
    const { form } = await open('vehiculo=veh-0042');

    expect(form.vehicle.value).toBe('veh-0042');
    expect(form.errorOf('vehicle')).toBe('');
  });

  it('is asked for when the address does not have it', async () => {
    const { form } = await open('');

    expect(form.vehicle.value).toBe('');
    expect(form.errorOf('vehicle')).toBe('');
  });

  it.each(['veh-', 'VEH-1', '<img src=x>', 'veh-1/../../x', ''])('is not trusted if it is %j', async (id) => {
    const { form, element } = await open(`vehiculo=${encodeURIComponent(id)}`);

    expect(form.vehicle.value).toBe('');
    expect(form.errorOf('vehicle')).toContain('El enlace no trae un vehículo válido');
    expect(element.innerHTML).not.toContain('<img');
  });

  it('can be written by hand', async () => {
    const { form, fill, send, sent } = await open('');
    fill();
    form.vehicle.value = 'veh-0007';

    await send();

    expect(sent[0].report.vehicleId).toBe('veh-0007');
  });
});

describe('report form', () => {
  it('every control has a label', async () => {
    const { element } = await open();

    expect(labelsOf(element)).toEqual(['Vehículo', 'Qué ha pasado', 'Descripción', 'Añadir mi ubicación aproximada (opcional)']);
  });

  it('says everything that is missing, takes the focus to the first problem and sends nothing', async () => {
    const { form, send, sent } = await open();

    await send();

    expect([form.errorOf('vehicle'), form.errorOf('type'), form.errorOf('description')]).toEqual([
      '',
      'Elige qué ha pasado',
      'Este dato es obligatorio',
    ]);
    expect(document.activeElement).toBe(form.type);
    expect(sent).toEqual([]);
  });

  it('if the vehicle and the type are wrong, the focus goes to the vehicle, which comes first', async () => {
    const { form, send } = await open('');
    form.description.value = REPORT.description;

    await send();

    expect([form.errorOf('vehicle'), form.errorOf('type')]).not.toContain('');
    expect(document.activeElement).toBe(form.vehicle);
  });

  it('sends the report without a location and opens the new incident by its id', async () => {
    const { fill, send, sent, answers, address, notices } = await open();
    fill();

    await send();
    answers[0].answer(incidents.open());
    await settle();

    expect(sent).toEqual([{ report: { ...REPORT, location: undefined }, key: 'key-1' }]);
    // Atrás no vuelve al formulario ya enviado.
    expect(address.history).toEqual(['#/incidencias/inc-0089']);
    expect(notices.textContent).toContain('Incidencia enviada. Gracias por avisar.');
  });

  it('sending with the keyboard does not reload the page', async () => {
    const { element, fill, sent } = await open();
    fill();

    const event = new Event('submit', { cancelable: true });
    element.dispatchEvent(event);
    await settle();

    expect(event.defaultPrevented).toBe(true);
    expect(sent).toHaveLength(1);
  });

  it('a double click sends it once', async () => {
    const { element, fill, sent } = await open();
    fill();
    const button = buttonNamed(element, 'Enviar incidencia');

    button?.click();
    button?.click();
    element.dispatchEvent(new Event('submit', { cancelable: true }));
    await settle();

    expect(sent).toHaveLength(1);
    expect(button?.disabled).toBe(true);
  });

  it('after a doubtful failure keeps what was written and repeats the key', async () => {
    const { form, fill, send, sent, answers, notices, address } = await open();
    fill();
    await send();
    answers[0].fail(ApiError.network(CORRELATION_ID, 'timeout'));
    await settle();
    expect(notices.textContent).toContain('No hay conexión con el servicio');
    expect(notices.textContent).toContain(CORRELATION_ID);
    expect(form.description.value).toBe(REPORT.description);

    await send();
    answers[1].answer(incidents.open());
    await settle();

    expect(sent.map(({ key }) => key)).toEqual(['key-1', 'key-1']);
    expect(address.read()).toBe('#/incidencias/inc-0089');
  });

  it('after a doubtful failure, other data take another key', async () => {
    const { form, fill, send, sent, answers } = await open();
    fill();
    await send();
    answers[0].fail(ApiError.network(CORRELATION_ID, 'timeout'));
    await settle();

    form.description.value = 'No frena ni acelera.';
    await send();

    expect(sent.map(({ key }) => key)).toEqual(['key-1', 'key-2']);
  });

  it.each([
    ['vehicleId', 'vehicle'],
    ['type', 'type'],
    ['description', 'description'],
    ['location.lat', 'location'],
  ])('the service refusing %s is shown in its field', async (field, name) => {
    const { form, fill, send, answers } = await open();
    fill();
    await send();
    const errors: FieldError[] = [{ field, message: 'is not valid' }];

    answers[0].fail(new ApiError({ status: 400, problem: { kind: 'validation', errors }, correlationId: CORRELATION_ID }));
    await settle();

    expect(form.errorOf(name)).toContain('El servicio no ha aceptado este dato');
    expect(document.activeElement?.id).toBe(`incident-${name}`);
  });

  it('a vehicle that does not exist is explained in its field, with the code for support in a notice', async () => {
    const { form, fill, send, answers, notices } = await open();
    fill();
    await send();

    answers[0].fail(new ApiError({ status: 404, problem: { kind: 'not-found' }, correlationId: CORRELATION_ID }));
    await settle();

    expect(form.errorOf('vehicle')).toBe('No hay ningún vehículo con ese identificador');
    expect(document.activeElement).toBe(form.vehicle);
    expect(notices.textContent).toContain(CORRELATION_ID);
  });

  it('leaving while it is being sent cancels it and does not navigate', async () => {
    const { fill, send, answers, leaving, address } = await open();
    fill();
    await send();

    leaving.abort();

    expect(answers[0].signal?.aborted).toBe(true);
    answers[0].fail(new CancelledError());
    await settle();
    expect(address.read()).toBe('#/antes');
  });
});

describe('location of the incident', () => {
  const tick = async (box: HTMLInputElement) => {
    box.click();
    await settle();
  };

  it('is not asked for until the user wants it', async () => {
    const { positions, fill, send } = await open();
    fill();

    await send();

    expect(positions).toHaveLength(0);
  });

  it('is shown before sending it, and is sent', async () => {
    const { form, fill, send, sent, positions, status } = await open();
    fill();

    await tick(form.location);
    positions[0].answer(HERE);
    await settle();
    expect(status()).toContain('Se enviará esta ubicación: 28.0725, -15.4514');
    await send();

    expect(sent[0].report).toEqual({ ...REPORT, location: HERE });
  });

  it('can be removed', async () => {
    const { form, fill, send, sent, positions, status } = await open();
    fill();
    await tick(form.location);
    positions[0].answer(HERE);
    await settle();

    await tick(form.location);
    expect(status()).toBe('No se enviará la ubicación.');
    await send();

    expect(sent[0].report.location).toBeUndefined();
  });

  it('if it cannot be obtained says so, and the report can be sent without it', async () => {
    const { form, fill, send, sent, positions, status } = await open();
    fill();

    await tick(form.location);
    positions[0].answer(null);
    await settle();

    expect(status()).toContain('No se ha podido obtener la ubicación');
    expect(form.location.checked).toBe(false);
    await send();
    expect(sent[0].report.location).toBeUndefined();
  });

  it('while it waits for the permission the form can be used and sent, and a late location changes nothing', async () => {
    const { form, fill, send, sent, answers, positions, status } = await open();
    await tick(form.location);
    expect(status()).toContain('Buscando tu ubicación');
    expect([form.vehicle, form.type, form.description].some(({ disabled }) => disabled)).toBe(false);
    fill();

    await send();
    expect(positions[0].signal?.aborted).toBe(true);
    expect(status()).toContain('la incidencia va sin ella');
    positions[0].answer(HERE);
    answers[0].fail(ApiError.network(CORRELATION_ID, 'timeout'));
    await settle();
    await send();

    expect(sent.map(({ report }) => report.location)).toEqual([undefined, undefined]);
    expect(sent.map(({ key }) => key)).toEqual(['key-1', 'key-1']);
  });

  it('the final notice says that the location did not arrive in time, also after a retry', async () => {
    const { form, fill, send, answers, notices } = await open();
    fill();
    await tick(form.location);
    await send();
    answers[0].fail(ApiError.network(CORRELATION_ID, 'timeout'));
    await settle();

    await send();
    answers[1].answer(incidents.open());
    await settle();

    expect(notices.textContent).toContain('Incidencia enviada sin tu ubicación, que no llegó a tiempo.');
  });

  it('the final notice says nothing about the location if the next search did find it', async () => {
    const { form, fill, send, answers, positions, notices } = await open();
    fill();
    await tick(form.location);
    await send();
    answers[0].fail(ApiError.network(CORRELATION_ID, 'timeout'));
    await settle();

    await tick(form.location);
    positions[1].answer(HERE);
    await settle();
    await send();
    answers[1].answer(incidents.open());
    await settle();

    expect(notices.textContent).toContain('Incidencia enviada. Gracias por avisar.');
  });

  it('an abandoned search does not overwrite the next one', async () => {
    const { form, positions, status } = await open();
    await tick(form.location);
    await tick(form.location);
    await tick(form.location);

    positions[0].answer(HERE);
    await settle();
    expect(status()).toContain('Buscando tu ubicación');
    positions[1].answer({ lat: 1, lon: 2 });
    await settle();

    expect(status()).toContain('1, 2');
  });

  it('leaving stops the search', async () => {
    const { form, positions, leaving, notices } = await open();
    await tick(form.location);

    leaving.abort();
    await settle();

    expect(positions[0].signal?.aborted).toBe(true);
    expect(notices.textContent).toBe('');
  });
});
