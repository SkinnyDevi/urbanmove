# ADR-009 · Audiencias (`aud`) en tokens JWT de usuario y de servicio

- **Estado:** **Propuesto** (requiere aprobación de todos los bloques A, B, C y D antes de modificar `docs/contracts/openapi/common.yaml`, según `AGENTS.md` §9.1).
- **Ámbito:** Todos los emisores de JWT (`services/identity` y los `ServiceTokenIssuer` de Lambdas/servicios) y los **12 verificadores de JWT** repartidos por los bloques A, B, C y D.
- **Relacionados:** [`AGENTS.md`](../../AGENTS.md) §3.1 y §9.1, [`docs/contracts/openapi/common.yaml`](../contracts/openapi/common.yaml), [`docs/architecture/reservations-rides.md`](../architecture/reservations-rides.md) y [`docs/architecture/reservation-expiration.md`](../architecture/reservation-expiration.md).

## Contexto

Actualmente los tokens JWT firmados con HS256 (secreto compartido `JWT_SECRET`) en UrbanMove incluyen `sub`, `roles`, `iat` y `exp`, pero **no** incluyen el claim estándar `aud` (RFC 7519 §4.1.3):

- Los tokens de usuario emitidos por `identity` (`NimbusTokenIssuer`) son tokens de **plataforma**, válidos frente a todos los microservicios orientados al cliente y en llamadas entre servicios que reenvían el `Authorization` humano (como `rides → reservations` o `reservations → availability`).
- Los tokens técnicos de servicio (emitidos por cada `ServiceTokenIssuer`, p. ej. `sub = svc-reservation-expiration`, `roles = [admin]` en `lambdas/reservation-expiration`, o el emisor equivalente en `lambdas/maintenance-detection`) comparten el mismo secreto simétrico `JWT_SECRET`.
- Sin `aud`, un token de servicio comprometido para un destino concreto podría presentarse ante **cualquier otro microservicio** que comparta `JWT_SECRET` y acepte el rol `admin` (hallazgo **R2-A1**).

Como mitigación inmediata dentro del Bloque A (sin cambiar contratos compartidos), `reservations` ha restringido `Caller.Service` exclusivamente a `POST /reservations/expirations` (devolviendo `403` en el resto de rutas) y `reservation-expiration` ha acotado el TTL del token de servicio a `60 s`. Sin embargo, esta mitigación no impide que un token de servicio sea aceptado por otros microservicios de otros bloques; resolver el problema a nivel de plataforma exige introducir `aud` de forma coordinada en los **12 verificadores de JWT** del repositorio.

## Decisión propuesta

Adoptar el claim `aud` en todos los JWT de UrbanMove diferenciando tokens de usuario (alcance de plataforma) y tokens de servicio (alcance estricto al servicio destino):

1. **Tokens de usuario (`identity` · `NimbusTokenIssuer`):**
   - Emiten `aud = "urbanmove-api"`.
   - Siguen siendo aceptados por todos los microservicios de la plataforma cuando el invocador es una cuenta humana (`Caller.Human`).
2. **Tokens técnicos de servicio (`ServiceTokenIssuer` de Lambdas y servicios):**
   - Emiten `aud` fijado exactamente al **servicio destino** (p. ej., `"urbanmove-reservations"` para `reservation-expiration → reservations`, `"urbanmove-maintenance"` para `maintenance-detection → maintenance`).
   - Cada `ServiceTokenIssuer` emite un token exclusivo para un único servicio destino, con TTL corto (`60 s`).

## Plan de migración en dos fases (sin cortes)

Dado que existen **12 verificadores de JWT** distribuidos entre todos los bloques y un único contrato compartido (`docs/contracts/openapi/common.yaml`), la adopción no puede hacerse en un único PR unilateral sin romper la integración entre servicios:

### Fase 1 · Emisión compatible hacia atrás
1. Aprobar la actualización de `docs/contracts/openapi/common.yaml` entre los bloques A, B, C y D documentando el claim `aud` y sus valores permitidos.
2. Actualizar todos los emisores:
   - `services/identity` (`NimbusTokenIssuer`) añade `aud = "urbanmove-api"` a los access tokens de usuario;
   - cada `ServiceTokenIssuer` (p. ej. `lambdas/reservation-expiration`, `lambdas/maintenance-detection`) añade `aud` igual a su servicio destino.
3. Durante esta fase, los 12 verificadores **ignoran** el claim `aud` si está presente, permitiendo desplegar emisores y verificadores sin acoplamiento temporal.

### Fase 2 · Verificación estricta por servicio
1. Una vez desplegados todos los emisores con `aud`, actualizar cada uno de los 12 verificadores de JWT (`TokenVerifier` y equivalentes en los bloques A, B, C y D) para exigir `aud`:
   - si el sujeto es una cuenta humana (`Caller.Human`), exigir `aud` conteniendo `"urbanmove-api"`;
   - si el sujeto es un servicio técnico (`Caller.Service`, prefijo `svc-`), exigir `aud` conteniendo **únicamente** la audiencia propia del servicio receptor (p. ej. `"urbanmove-reservations"` en `reservations`), rechazando con `401 Unauthorized` cualquier audiencia distinta o ausente.
2. Actualizar los tests de contrato y smoke para emitir `aud` en sus tokens sintéticos.

## Consecuencias

- **Seguridad (cierre definitivo de R2-A1):** un token de servicio emitido para `reservations` deja de ser válido frente a `rides`, `maintenance`, `profiles`, `inventory` o cualquier otro servicio aunque compartan `JWT_SECRET`.
- **Coordinación obligatoria:** el cambio en `docs/contracts/openapi/common.yaml` afecta a todos los servicios del monorepo y **requiere aprobación explícita de los bloques A, B, C y D** (`AGENTS.md` §9.1) antes de iniciar la Fase 1.
- **Compatibilidad mientras permanezca en estado «Propuesto»:** ni `services/identity` ni `docs/contracts/openapi/common.yaml` se modifican todavía; `reservations` mantiene activa la restricción de `Caller.Service` a `POST /reservations/expirations` y el TTL de `60 s` como defensa en profundidad permanente.
