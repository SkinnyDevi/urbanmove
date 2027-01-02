# user-app

Bloque A. La app con la que una persona se registra, reserva un vehículo, viaja, consulta su historial e informa de incidencias. Está hecha en **TypeScript** sin framework (Vite para compilar, Vitest para los tests) y pensada primero para el móvil.

**Abrirla en local:** con `docker compose up -d` levantado, entra en <http://localhost:8096> y crea una cuenta.

## Pantallas

| Dirección | Para qué | Servicios que usa |
|---|---|---|
| `#/registro`, `#/entrar` | Crear la cuenta y entrar | identity |
| `#/` | Averigua qué tiene la persona en marcha y la lleva allí: su viaje, su reserva o los vehículos | rides, reservations |
| `#/vehiculos` | Vehículos libres por zona y tipo; reservar o empezar un viaje | availability, zones, reservations, rides |
| `#/reserva` | Cuenta atrás de la reserva; empezar el viaje o cancelarla | reservations, rides, zones |
| `#/viaje` | Cronómetro y fin del viaje, eligiendo la zona de destino | rides, reservations, zones |
| `#/historial`, `#/historial/viajes/{id}` | Viajes, actividad y detalle con duración y coste | rides, history, zones |
| `#/incidencias`, `#/incidencias/{id}`, `#/incidencias/nueva?vehiculo={id}` | Informar de un problema y seguir los avisos propios | incidents, zones |
| `#/perfil` | Editar los datos y darse de baja | profiles, identity, zones; para la baja, también rides y reservations |

Sin sesión, cualquier dirección lleva a `#/entrar`. También al volver con Atrás desde otra web, si el navegador había guardado la página en memoria: en esa copia la sesión seguiría abierta aunque después se hubiera salido.

## Quién decide

La app no aplica reglas de negocio: las decide cada servicio y la app cuenta el resultado.

- **Una reserva caduca cuando lo dice `reservations`.** La cuenta atrás usa `expiresAt` y la hora del servidor (cabecera `Date`), porque el reloj del móvil puede estar mal. Al llegar a cero, la app pregunta.
- **El coste es el `preliminaryCost` de `rides`.** Las tarifas no están en la app.
- **Los listados van con retraso.** El vehículo que se acaba de reservar se oculta aunque `availability` aún lo dé por libre, y lo recién creado se lee por su id.
- **Un `409` se explica.** Si ya había una reserva o un viaje en marcha, la app lo abre. Si el vehículo ya no está libre, avisa y recarga la lista.

## Cuando se pierde una respuesta

Cada petición se corta a los 3 s y se intenta hasta tres veces, siempre con la misma `Idempotency-Key`. Si aun así no hay respuesta, la app no da la operación por fallida: busca la reserva o el viaje durante el tiempo que todavía puede tardar en aparecer, y lo recuerda aunque se recargue la página.

```mermaid
sequenceDiagram
    actor P as Persona
    participant A as user-app
    participant R as rides
    P->>A: Empezar viaje
    A->>R: POST /rides (clave K)
    R--xA: sin respuesta en 3 s
    A->>R: POST /rides (clave K, hasta 3 intentos)
    R--xA: sin respuesta
    A-->>P: «Estamos comprobando si se ha hecho»
    loop mientras aún pueda aparecer
        A->>R: GET /rides?status=ACTIVE
    end
    R-->>A: viaje activo
    A-->>P: abre #/viaje
```

`PATCH /profiles/me` es la excepción: no lleva clave, así que no se repite solo. Envía la `version` leída. Si otro dispositivo guardó antes, la app enseña los datos nuevos sin perder lo escrito.

## Darse de baja

La baja usa dos servicios, y cada uno borra lo suyo. El orden es fijo, y la app comprueba antes todo lo que puede impedirla:

1. Con un viaje en curso no se puede: hay que terminarlo.
2. La última cuenta administradora activa tampoco puede darse de baja.
3. Si hay una reserva activa, se cancela.
4. `DELETE /profiles/me` borra los datos personales.
5. `DELETE /auth/me` cierra la cuenta, y la app cierra la sesión.

Antes del paso 4 se guarda una marca en `localStorage`. Si la baja se queda a medias, la app la ofrece de nuevo al recargar o al volver a entrar.

## Cómo habla con los servicios

El navegador solo habla con un origen. nginx (en Docker) o Vite (en desarrollo) reenvían `/api/<servicio>/...` a `identity`, `profiles`, `zones`, `availability`, `reservations`, `rides`, `history` e `incidents`, así que **no hace falta CORS**. Cualquier otra ruta de `/api` recibe un `404` de nginx, también el `/health` de cada servicio.

Lo que cumple de `AGENTS.md`:

- **Timeout de 3 s y reintentos con *backoff* exponencial y *jitter*** (6.4), solo en fallos transitorios: `src/infrastructure/httpClient.ts`.
- **`X-Correlation-Id`** en cada petición (6.1). Los errores muestran el código para buscar la petición en los logs.
- **`Idempotency-Key`** en cada `POST` menos el login (5.5): `src/application/idempotentActions.ts`.
- **Errores RFC 7807** (3.1): `src/application/problem.ts` distingue los que la app sabe explicar.
- **Logs JSON** de nginx con `correlationId` (6.2), sin la consulta ni el token.
- **Sin XSS**: el DOM se construye con `h()` y texto, nunca con `innerHTML`, y nginx envía una `Content-Security-Policy` estricta.

En el navegador solo se guardan el token y el trayecto pendiente de confirmar, en `sessionStorage`, y la marca de baja a medias, en `localStorage`.

## Estructura

| Carpeta | Contenido |
|---|---|
| `src/domain/` | Reserva, viaje, incidencia, perfil y sesión, con un tipo por estado. No conoce `fetch`, el DOM ni el almacenamiento |
| `src/application/` | Flujos de trabajo y puertos (`ports/`, uno por grupo de servicios) |
| `src/infrastructure/` | Cliente HTTP, adaptadores de los servicios, almacenamiento, ubicación y hora del servidor |
| `src/interfaces/ui/` | Router, marco, piezas comunes y las pantallas de `account/`, `trip/` y `activity/` |
| `src/composition/` | Conecta las piezas por constructor: `core.ts` crea lo común y cada *feature* aporta sus pantallas |

`test/architectureBoundaries.test.ts` comprueba qué puede importar cada carpeta.

**Añadir una pantalla:** su dirección va en `interfaces/ui/routes.ts`, la vista en la carpeta de su *feature* y el registro en `composition/<feature>Feature.ts`. Cada pantalla recibe una `AbortSignal` que se aborta al salir: hay que pasarla a todas las peticiones y esperas.

## Desarrollo

Necesita Node 26. Si no lo tienes, la imagen Docker compila la app y ejecuta los tests al construirse.

```bash
cd apps/user-app
npm ci
npm test                # dominio, flujos, adaptadores y pantallas (jsdom)
npm run test:contract   # peticiones y respuestas contra docs/contracts/openapi
npm run dev             # http://localhost:5174, con los servicios de docker compose en sus puertos
npm run build           # comprueba los tipos y genera dist/
```

Los tests de contrato van aparte porque leen `docs/`, que queda fuera del contexto de Docker. La CI los ejecuta cuando cambian la app o los contratos.

Con todo el sistema levantado, la prueba de humo recorre el flujo completo a través de nginx:

```bash
bash infra/local/smoke/user-app-flow.sh
```

## En AWS

La imagen es la misma y cambian dos variables:

| Variable | En Docker | En ECS |
|---|---|---|
| `DNS_RESOLVER` | `127.0.0.11` | El DNS de la VPC, p. ej. `169.254.169.253` |
| `SERVICE_DOMAIN` | vacía | El dominio de Cloud Map con su punto inicial, p. ej. `.urbanmove.local` |

El navegador solo ofrece la ubicación por HTTPS o en `localhost`. Sin ella, las incidencias se envían igual.

## Límites conocidos

- **Otra pestaña abierta conserva su sesión tras la baja** hasta que caduca el token (8 h como máximo), porque los servicios validan el JWT sin consultar a `identity`.
- **Un viaje recién empezado en otro dispositivo** puede no verse al darse de baja en ese mismo instante, por el retraso del listado. Se puede terminar desde ese dispositivo, o lo cierra una cuenta administradora.
- **Recargar `#/reserva` o `#/viaje` justo después de crearlos** puede decir que no hay nada, por el retraso del listado. Aparece al cambiar de pantalla.
- **Tras un viaje muy corto**, la reserva con la que empezó puede seguir activa unos segundos en `reservations`. La app no la ofrece, pero para reservar de nuevo hay que esperar a que el servicio la cierre. Si se recarga la página en ese momento, vuelve a verse.
- **Si la sesión caduca al reservar o empezar un viaje**, al volver a entrar la app puede pasar unos segundos comprobando algo que no se llegó a crear.
- **Si la sesión caduca mientras se envía una incidencia**, repetirla después de entrar puede duplicarla: las claves se olvidan al cerrar la sesión.
