/** Informar de una incidencia: comprobar lo escrito y enviarlo una sola vez. */
import { descriptionProblem, INCIDENT_TYPES, isClosed, type Incident, type IncidentReport } from '../domain/incident';
import type { IdempotentActions } from './idempotentActions';
import type { IncidentReporter } from './ports/activityPorts';
import type { RequestOptions } from './ports/devicePorts';

/** Lo escrito en el formulario, sin comprobar. */
export interface IncidentDraft {
  vehicleId: string;
  type: string;
  description: string;
}

export type DraftProblems = Record<keyof IncidentDraft, string | null>;

export type DraftCheck = { kind: 'valid'; report: IncidentReport } | { kind: 'invalid'; problems: DraftProblems };

const VEHICLE_ID = /^veh-[a-z0-9-]+$/;

/** Identificador con el formato del contrato, o null: sirve para lo que llega en la dirección, que puede ser cualquier cosa. */
export function vehicleIdFrom(text: string | null): string | null {
  return text !== null && VEHICLE_ID.test(text) ? text : null;
}

export function checkDraft(draft: IncidentDraft): DraftCheck {
  // Los móviles ponen la primera letra en mayúscula y un espacio al final.
  const vehicleId = vehicleIdFrom(draft.vehicleId.trim().toLowerCase());
  const type = INCIDENT_TYPES.find((known) => known === draft.type);
  const { description } = draft;
  const wrongDescription = descriptionProblem(description);
  if (vehicleId !== null && type !== undefined && wrongDescription === null) {
    return { kind: 'valid', report: { vehicleId, type, description } };
  }
  return {
    kind: 'invalid',
    problems: {
      vehicleId: vehicleId === null ? 'Escribe el identificador del vehículo, por ejemplo veh-0042' : null,
      type: type === undefined ? 'Elige qué ha pasado' : null,
      description: wrongDescription,
    },
  };
}

export class IncidentWorkflow {
  constructor(
    private readonly incidents: IncidentReporter,
    private readonly actions: IdempotentActions,
  ) {}

  /**
   * Repetir los mismos datos tras un fallo dudoso no crea otra incidencia, salvo que la de entonces ya esté cerrada: quien
   * vuelve a avisar de lo mismo cuenta un problema nuevo. Con otros datos siempre es una incidencia distinta.
   */
  report(report: IncidentReport, options: RequestOptions): Promise<Incident> {
    return this.actions.run(
      { name: 'report-incident', data: report },
      (key) => this.incidents.report(report, key, options),
      (incident) => !isClosed(incident),
    );
  }
}
