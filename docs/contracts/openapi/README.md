# Contratos REST (OpenAPI 3.1)

Responsable transversal: **bloque A**.

Ningún servicio puede crear o cambiar un endpoint sin que su contrato esté aquí (`AGENTS.md` 3.1).

## Ficheros

| Fichero | Servicio | Bloque | Puerto local |
|---|---|---|---|
| `common.yaml` | Componentes comunes: JWT, `X-Correlation-Id`, `Idempotency-Key`, errores RFC 7807, `/health` | todos | — |
| `inventory.yaml` | inventory | B | 8081 |
| `availability.yaml` | availability | B | 8082 |
| `zones.yaml` | zones | B | 8083 |
| `maintenance.yaml` | maintenance | B | 8084 |
| `relocation.yaml` | relocation | B | 8085 |
| `telemetry.yaml` | telemetry | B | 8086 |
| `acquisitions.yaml` | acquisitions | B | 8087 |
| `history.yaml` | history | C | 8088 |
| `analytics.yaml` | analytics (modularizado en `analytics/dm_*.yaml`) | C | 8089 |
| `identity.yaml` | identity | A | 8091 |
| `profiles.yaml` | profiles | A | 8092 |
| `reservations.yaml` | reservations | A | 8093 |
| `rides.yaml` | rides | A | 8094 |
| `incidents.yaml` | incidents | A | 8095 |

Falta el del bloque D (`notifications`). Cada uno debe seguir las mismas reglas; los tests lo comprueban solos en cuanto se añade el fichero. (`user-app` usa el puerto local 8096, al igual que `maintenance-app` usa el 8090.)

## Reglas que cumplen todos

- **`GET /health`** sin autenticación: `200` si el servicio y sus dependencias responden, `503` si no (`AGENTS.md` 6.3).
- **JWT** obligatorio en todo lo demás (`bearerJwt`). Los roles permitidos de cada operación están en su `description`.
- **`X-Correlation-Id`** opcional en la petición y devuelto siempre en la respuesta (`AGENTS.md` 6.1).
- **Errores** en `application/problem+json` (RFC 7807) con `correlationId` obligatorio. Una transición de estado ilegal devuelve `409` con `type: /problems/invalid-state-transition`, `currentState` y `action`. Las acciones también pueden devolver `409` por una edición simultánea (`/problems/concurrent-update`) o por reutilizar una `Idempotency-Key` (`/problems/idempotency-key-reused`).
- **`Idempotency-Key`** obligatoria en todos los `POST` (`AGENTS.md` 5.5). Única excepción: un `POST` que sea idempotente por sí mismo, declarado con `x-naturally-idempotent` y su motivo (lo comprueba el contract-validator). Actualmente solo `POST /telemetry/readings` (una lectura que no es posterior a la última se ignora), `POST /auth/login` (autenticar credenciales no modifica estado) y `POST /reservations/expirations` (cada reserva vencida transiciona a `EXPIRED` como máximo una vez por bloqueo optimista).
- **Mismos tipos que los eventos.** `vehicleId`, `zoneId`, `vehicleType`, `money`… se referencian desde `../asyncapi/schemas/common.schema.json`. Un formato se cambia en un solo sitio. Excepción: los campos que pueden ser `null` se escriben como `type: [string, 'null']` con su `pattern`, porque `oneOf: [$ref, null]` no se resuelve bien al validar.
- **Acciones como `POST /recurso/{id}/accion`.** En `maintenance` y `relocation`, cada acción del técnico es una operación que aplica una transición de la máquina de estados (`docs/architecture/vehicle-state-machine.md`). Así el contrato refleja el dominio y no se puede escribir un estado arbitrario.

## Cómo validar

```bash
cd tools
mvn -pl contract-validator test
```

`OpenApiContractsTest` lee cada fichero con swagger-parser, resuelve todas las referencias y comprueba las reglas de arriba.

## Decisiones abiertas

1. ~~**Doble reserva** (con el bloque A).~~ **Resuelta en [ADR-007](../../adr/ADR-007-reservas-sin-doble-reserva.md)** (D2, D4 y D5, pendiente de aprobación del equipo): `availability` se mantiene de solo lectura por REST (ADR-004 no cambia); `reservations` consulta `GET /availability/vehicles/{vehicleId}` y evita la doble reserva con candados transaccionales (`VEHICLE#<id>#HOLD`, `USER#<id>#HOLD` y comprobación del marcador `VEHICLE#<id>#RIDE`) en una única `TransactWriteItems` más expiración perezosa; `rides` consulta `GET /reservations/vehicles/{vehicleId}/hold` y `reservations` consume `RideStarted` y `RideFinished` para convertir reservas, mantener el marcador de viaje activo y compensar carreras entre reservas y viajes sin reserva. *(Planteamiento inicial: availability solo es de lectura por REST. Si reservations debe bloquear el vehículo de forma síncrona, se añadirá una operación en `availability.yaml` con bloqueo optimista.)*
2. ~~**Identidad de las Lambdas.**~~ **Resuelta en [`common.yaml`](common.yaml) e [`identity.yaml`](identity.yaml)** (D1, pendiente de aprobación del equipo): se formaliza definitivamente el JWT HS256 firmado con `JWT_SECRET` y claims `sub`, `roles`, `iat` y `exp`, con tokens de usuario emitidos por `identity` (`sub = usr-…`, validez 8 h) y tokens de servicio firmados con `ServiceTokenIssuer` (`sub = svc-<emisor>`, `roles = [admin]`, validez 15 min). *(Planteamiento inicial: `maintenance-detection` llama a `POST /maintenance-orders`. Necesita un JWT de servicio; el formato lo decide el bloque A junto con el de usuario. **Provisional:** la Lambda firma con `JWT_SECRET` un token `sub = svc-maintenance-detection`, `roles = [admin]` — ver `docs/architecture/maintenance-detection.md`.)*
3. **Puertos.** Los de la tabla son una propuesta para el `docker-compose.yml` (puertos del bloque A 8091–8095 y `user-app` en 8096 pendientes de confirmar con el bloque D, D9).
