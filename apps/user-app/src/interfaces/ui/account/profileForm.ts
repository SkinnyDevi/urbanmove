/** Formulario del perfil: envía solo lo que cambia y, si no se puede guardar, conserva lo que la persona ha escrito. */
import { editable, type ProfileWorkflow, type SaveResult } from '../../../application/profileWorkflow';
import { zoneName, type ZoneDirectory } from '../../../application/zoneDirectory';
import { fullNameProblem } from '../../../domain/account';
import type { VehicleType, Zone } from '../../../domain/fleet';
import { phoneProblem, type EditableProfile, type Profile } from '../../../domain/profile';
import { h, replaceChildren, select } from '../dom';
import { allValid, createForm, field } from '../forms';
import { VEHICLE_TYPE } from '../labels';
import { loadable } from '../loading';
import type { Notifier } from '../notifier';
import { formAlert, submitFor, supportCode } from './formFeedback';

export interface ProfileFormOptions {
  profile: Profile;
  workflow: ProfileWorkflow;
  zones: ZoneDirectory;
  notifier: Notifier;
  signal: AbortSignal;
}

const CONFLICT =
  'Se ha guardado otro cambio en tu perfil mientras lo editabas. Hemos cargado los datos nuevos y mantenido lo que has escrito: ' +
  'revísalo y vuelve a guardar.';
const NOT_SAVED = 'Tus cambios no se han guardado, pero siguen en el formulario.';

export function profileForm({ profile, workflow, zones, notifier, signal }: ProfileFormOptions): HTMLElement {
  /** Lo último que se sabe que hay guardado. */
  let current = profile;
  const { fields, elements, read, write } = profileFields(profile, zones, signal);
  const alert = formAlert();
  const show = (result: Exclude<SaveResult, { kind: 'unchanged' }>) => {
    current = result.profile;
    write(result.kind === 'saved' ? editable(result.profile) : result.draft);
    if (result.kind === 'saved') {
      notifier.ok('Perfil guardado.');
    } else if (result.kind === 'conflict') {
      alert.show(h('p', {}, CONFLICT), supportCode(result.reason.correlationId));
    } else {
      alert.showError(result.reason, h('p', {}, NOT_SAVED));
    }
  };
  const save = async (form: HTMLFormElement) => {
    alert.clear();
    const desired = read();
    const phoneError = desired.phone === null ? null : phoneProblem(desired.phone);
    if (!allValid([[fields.fullName, fullNameProblem(desired.fullName)], [fields.phone, phoneError]])) {
      return;
    }
    const result = await submitFor({ form, fields, notifier }, () => workflow.save(current, desired, { signal }));
    if (result?.kind === 'unchanged') {
      notifier.ok('No hay cambios que guardar.');
    } else if (result) {
      show(result);
    }
  };
  const form = createForm((sent) => void save(sent), ...elements, alert.element, h('button', { type: 'submit', class: 'primary' }, 'Guardar'));
  form.className = 'form';
  return form;
}

/** Los campos, y cómo pasar de lo que se ve en ellos a los datos del perfil y al revés. */
function profileFields(profile: Profile, zones: ZoneDirectory, signal: AbortSignal) {
  const fullName = h('input', { type: 'text', autocomplete: 'name' });
  const email = h('input', { type: 'email', readonly: true, autocomplete: 'email', value: profile.email });
  const phone = h('input', { type: 'tel', autocomplete: 'tel' });
  const vehicle = select([{ value: '', label: 'Sin preferencia' }, ...vehicleOptions()], '');
  const zone = zoneSelect(zones, signal);
  const notifications = h('input', { type: 'checkbox' });
  const fields = {
    fullName: field({ id: 'profile-name', label: 'Nombre completo', control: fullName }),
    phone: field({ id: 'profile-phone', label: 'Teléfono (opcional)', control: phone, hint: 'Por ejemplo, +34 612 345 678' }),
    preferredVehicleType: field({ id: 'profile-vehicle', label: 'Vehículo preferido', control: vehicle }),
    homeZoneId: field({ id: 'profile-zone', label: 'Zona habitual', control: zone.control }),
    notificationsEnabled: field({ id: 'profile-notifications', label: 'Recibir avisos', control: notifications }),
  };
  fields.homeZoneId.element.append(zone.loading);
  const readOnlyEmail = field({ id: 'profile-email', label: 'Correo', control: email, hint: 'No se puede cambiar.' });
  const write = (shown: EditableProfile) => {
    fullName.value = shown.fullName;
    phone.value = shown.phone ?? '';
    vehicle.value = shown.preferredVehicleType ?? '';
    zone.choose(shown.homeZoneId ?? '');
    notifications.checked = shown.notificationsEnabled;
  };
  const read = (): EditableProfile => ({
    fullName: fullName.value.trim(),
    phone: phone.value.trim() || null,
    preferredVehicleType: (vehicle.value || null) as VehicleType | null,
    homeZoneId: zone.control.value || null,
    notificationsEnabled: notifications.checked,
  });
  write(profile);
  const { fullName: name, ...others } = fields;
  const elements = [name, readOnlyEmail, ...Object.values(others)].map(({ element }) => element);
  return { fields, elements, read, write };
}

function vehicleOptions() {
  return Object.entries(VEHICLE_TYPE).map(([value, label]) => ({ value, label }));
}

/** Se puede usar aunque las zonas tarden o fallen: hasta entonces ofrece la que ya estaba elegida y dejarla vacía. */
function zoneSelect(directory: ZoneDirectory, signal: AbortSignal) {
  const control = h('select');
  let zones: readonly Zone[] = [];
  const choose = (zoneId: string) => {
    const ids = zones.map((zone) => zone.zoneId);
    const offered = zoneId === '' || ids.includes(zoneId) ? ids : [zoneId, ...ids];
    const options = offered.map((id) => h('option', { value: id }, zoneName(zones, id)));
    replaceChildren(control, h('option', { value: '' }, 'Sin zona habitual'), ...options);
    control.value = zoneId;
  };
  const loading = loadable({
    load: (options) => directory.all(options),
    render: (all) => {
      zones = all;
      choose(control.value);
      return null;
    },
    signal,
  });
  return { control, choose, loading };
}
