/** Formulario para informar de una incidencia. Al enviarla se abre su detalle por id: el listado puede ir con retraso. */
import { ApiError } from '../../../application/apiError';
import { checkDraft, vehicleIdFrom, type IncidentWorkflow } from '../../../application/incidentWorkflow';
import type { DeviceLocator } from '../../../application/ports/devicePorts';
import type { IncidentReport } from '../../../domain/incident';
import { h, select } from '../dom';
import { allValid, createForm, field, submit, type Field } from '../forms';
import type { Notifier } from '../notifier';
import { links, type ScreenContext } from '../routes';
import { INCIDENT_TYPE } from './labels';
import { LocationField } from './locationField';

export interface NewIncidentDependencies {
  workflow: IncidentWorkflow;
  locator: DeviceLocator;
  notifier: Notifier;
}

export class NewIncidentView {
  readonly element: HTMLFormElement;
  private readonly vehicleId: Field;
  private readonly type = typeField();
  private readonly description = descriptionField();
  private readonly location: LocationField;

  constructor(
    private readonly deps: NewIncidentDependencies,
    private readonly context: ScreenContext,
  ) {
    const { locator, notifier } = deps;
    this.vehicleId = vehicleField(context.query.get('vehiculo'));
    this.location = new LocationField({ id: 'incident-location', locator, notifier, signal: context.signal });
    this.element = createForm(
      () => this.onSubmit(),
      ...Object.values(this.fields()).map(({ element }) => element),
      h('div', { class: 'actions' }, h('button', { type: 'submit', class: 'primary' }, 'Enviar incidencia')),
    );
    this.element.classList.add('form');
  }

  private fields() {
    return { vehicleId: this.vehicleId, type: this.type, description: this.description, location: this.location.field };
  }

  private onSubmit(): void {
    const { vehicleId, type, description } = this;
    const check = checkDraft({ vehicleId: vehicleId.control.value, type: type.control.value, description: description.control.value });
    if (check.kind === 'valid') {
      void this.send(check.report);
      return;
    }
    const { problems } = check;
    allValid([[vehicleId, problems.vehicleId], [type, problems.type], [description, problems.description]]);
  }

  private async send(report: IncidentReport): Promise<void> {
    const { workflow, notifier } = this.deps;
    const { signal, navigation } = this.context;
    let unknownVehicle = false;
    await submit({ form: this.element, fields: this.fields(), notifier }, async () => {
      try {
        const { location, missed } = this.location.take();
        const { incidentId } = await workflow.report({ ...report, location }, { signal });
        notifier.ok(`Incidencia enviada${missed ? ' sin tu ubicación, que no llegó a tiempo' : ''}. Gracias por avisar.`);
        navigation.replaceWith(links.incidentDetail(incidentId));
      } catch (error) {
        unknownVehicle = error instanceof ApiError && error.problem.kind === 'not-found';
        throw error;
      }
    });
    if (unknownVehicle) {
      // Además del aviso, que lleva el código de soporte. Con los controles ya activos, para que admitan el foco.
      allValid([[this.vehicleId, 'No hay ningún vehículo con ese identificador']]);
    }
  }
}

/** Relleno con el vehículo de la dirección si su formato es válido; se puede corregir. */
function vehicleField(suggested: string | null): Field {
  const known = vehicleIdFrom(suggested);
  const control = h('input', { type: 'text', value: known ?? '', autocomplete: 'off', autocapitalize: 'none', spellcheck: 'false' });
  const vehicle = field({ id: 'incident-vehicle', label: 'Vehículo', control, hint: 'Su identificador, por ejemplo veh-0042.' });
  if (suggested !== null && known === null) {
    vehicle.showError('El enlace no trae un vehículo válido: escribe aquí su identificador');
  }
  return vehicle;
}

function typeField(): Field {
  const options = Object.entries(INCIDENT_TYPE).map(([value, label]) => ({ value, label }));
  const control = select([{ value: '', label: 'Elige una opción' }, ...options], '');
  return field({ id: 'incident-type', label: 'Qué ha pasado', control });
}

function descriptionField(): Field {
  return field({
    id: 'incident-description',
    label: 'Descripción',
    control: h('textarea', { rows: 5 }),
    hint: 'Cuenta qué has visto, en 1000 caracteres como máximo.',
  });
}
