# ADR-010 · Cálculo de cantidad sugerida y reserva de superávit en `relocation-engine`

- **Estado:** **Propuesto** (pendiente de acuerdo conjunto entre los bloques A, B, C y D).
- **Ámbito:** `lambdas/relocation-engine` (Bloque C), `docs/datamarts/schemas/dm_demand.schema.json`, `docs/contracts/asyncapi/examples/DemandHotspotDetected.json` y consumidores `services/relocation` / `apps/maintenance-app` (Bloque B).
- **Relacionados:** [`AGENTS.md`](../../AGENTS.md) §5.4 y §7.2, [`docs/datamarts/README.md`](../datamarts/README.md) §5.7, [`docs/contracts/asyncapi/schemas/payloads/DemandHotspotDetected.payload.schema.json`](../contracts/asyncapi/schemas/payloads/DemandHotspotDetected.payload.schema.json).

## Contexto

El Data Mart `dm_demand` define los umbrales de detección de demanda en `docs/datamarts/schemas/dm_demand.schema.json`:

- `hotspotMaxAvailable = 3` (una zona está en déficit si `availableAtEnd < 3`);
- `hotspotMinSignals = 10` (una zona está en déficit si `demandSignals > 10`);
- `surplusMinAvailable = 6` (una zona solo es elegible como origen con superávit si `availableAtEnd >= 6`).

Sin embargo, el contrato y el ejemplo oficial `docs/contracts/asyncapi/examples/DemandHotspotDetected.json` muestran una zona en déficit con `availableVehicles = 2` y `demandSignals = 14` para la que se propone `suggestedQuantity = 5` desde `las-canteras`:

- Si el objetivo fuera únicamente salir del umbral de hotspot (`hotspotMaxAvailable = 3`), bastaría con mover `1` vehículo (`3 - 2 = 1`), dejando a la zona al borde de volver a disparar una alerta en el siguiente ciclo.
- Mover `5` vehículos desde `availableVehicles = 2` deja a la zona destino con **`7` vehículos disponibles** (`2 + 5 = 7`), un objetivo operativo sustancialmente mayor que `hotspotMaxAvailable`.
- Además, si no se protege un remanente mínimo en la zona origen (`surplusReserve`), una propuesta ambiciosa podría vaciar la zona de superávit y provocar un déficit en cascada en la siguiente ventana horaria.

Es necesario formalizar la relación entre estos umbrales y acordarla entre los bloques A, B, C y D para garantizar consistencia entre analítica (`dm_demand`), motor de recolocación (`relocation-engine`) y ejecución de órdenes en campo (`services/relocation` y `apps/maintenance-app`).

## Decisión propuesta

En la estrategia heurística base `ThresholdRuleRelocationStrategy`, parametrizar el cálculo de `suggestedQuantity` mediante dos variables configurables por entorno y una regla de agotamiento intra-ejecución:

1. **Parámetros configurables (valores por defecto alineados con el ejemplo AsyncAPI):**
   - `TARGET_AVAILABLE_VEHICLES = 7` (objetivo de disponibilidad a restaurar en la zona con déficit).
   - `SURPLUS_RESERVE = 3` (reserva mínima que debe permanecer en la zona origen; debe cumplir `0 <= SURPLUS_RESERVE < surplusMinAvailable`).

2. **Fórmula de cantidad sugerida:**
   ```text
   targetDeficit       = max(1, targetAvailableVehicles - deficitSlot.availableAtEnd())
   transferableSurplus = sourceRemainingAvailable - surplusReserve
   suggestedQuantity   = max(1, min(targetDeficit, transferableSurplus))
   ```
   - Para el ejemplo oficial (`availableAtEnd = 2`, `las-canteras` con `>= 8` vehículos), `targetDeficit = 7 - 2 = 5`, reproduciendo `suggestedQuantity = 5`.
   - En ningún caso una propuesta deja la zona origen por debajo de `SURPLUS_RESERVE`.

3. **Selección determinista y agotamiento intra-ejecución:**
   - Los hotspots se procesan por tipo de vehículo (`BIKE` y `SCOOTER` de forma independiente), ordenados por `demandSignals` descendente, `availableAtEnd` ascendente y `zoneId` ascendente.
   - Las zonas origen candidatas deben cumplir `candidateZoneId != deficitZoneId` y `sourceRemainingAvailable >= surplusMinAvailable`, ordenadas por:
     1. mayor superávit neto (`sourceRemainingAvailable - demandSignals`),
     2. mayor `sourceRemainingAvailable`,
     3. `zoneId` ascendente.
   - Cada propuesta descuenta `suggestedQuantity` del pool `sourceRemainingAvailable` de la zona origen elegida dentro de la misma ejecución, evitando sobreasignar la misma zona a múltiples hotspots simultáneos.

4. **Hotspots sin superávit disponible:**
   - Si ninguna zona cumple `sourceRemainingAvailable >= surplusMinAvailable`, no se emite un evento inválido; se contabiliza en `skippedWithoutSurplus` y el adaptador de entrada registra un log estructurado `WARN` con `correlationId`.

## Alternativas descartadas

- **Restaurar únicamente hasta `hotspotMaxAvailable` (`3 - availableAtEnd`):** genera traslados mínimos de 1–2 vehículos que provocan oscilación continua (efecto *flapping*) en la zona destino.
- **Usar `demandSignals - availableAtEnd` sin cota superior:** en picos de demanda muy altos (`demandSignals = 30`) propondría cantidades desproporcionadas respecto a la capacidad real de las furgonetas de mantenimiento y drenaría rápidamente las zonas origen.
- **Ignorar la reserva en origen (`SURPLUS_RESERVE = 0`):** resuelve un déficit trasladándolo inmediatamente a la zona donante.
- **Emitir el evento con `suggestedSourceZoneId = null` o `suggestedQuantity = 0` cuando no hay superávit:** incumple `DemandHotspotDetected.payload.schema.json` (ambos campos son obligatorios y `suggestedQuantity >= 1`).

## Consecuencias

- **Coherencia con el contrato:** `ThresholdRuleRelocationStrategy` reproduce exactamente el ejemplo de `DemandHotspotDetected.json` sin modificar los esquemas AsyncAPI ni `dm_demand`.
- **Operación más estable:** se reduce el riesgo de vaciar zonas origen y se evita sobreasignación cuando coinciden varios hotspots en la misma hora.
- **Configurabilidad sin recompilar:** los bloques B, C y D pueden ajustar `TARGET_AVAILABLE_VEHICLES` y `SURPLUS_RESERVE` en Docker Compose o Terraform tras validar la capacidad operativa de las rutas en `apps/maintenance-app`.
- **Extensibilidad hacia `PREDICTIVE_MODEL`:** los mismos parámetros de seguridad (`SURPLUS_RESERVE` y reserva intra-ejecución) podrán reutilizarse como salvaguardas cuando se incorpore la estrategia predictiva.
- **Pendiente de aprobación:** confirmar entre A, B, C y D si los valores por defecto (`7` y `3`) coinciden con la capacidad típica de una orden de recolocación en `services/relocation` y `apps/maintenance-app`, o si conviene añadir un tope máximo por orden (`MAX_QUANTITY_PER_ORDER`).
