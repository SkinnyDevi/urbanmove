# maintenance-app

Bloque B. La app del técnico de mantenimiento y operaciones, hecha en **TypeScript** sin framework (Vite para compilar, Vitest para los tests). Pensada primero para el móvil.

**Abrirla en local:** con `docker compose up -d` levantado, entra en <http://localhost:8090>.

## Qué hace

| Pestaña | Para qué | Servicios que usa |
|---|---|---|
| **Mantenimiento** | Bandeja de órdenes activas (por zona o solo las mías) y sus acciones: retirar, cargar, reparar, marcar listo, devolver al servicio (eligiendo zona) o cancelar (con motivo) | maintenance, zones |
| **Recolocación** | Coger una orden, empezarla y completarla eligiendo los vehículos que se han movido | relocation, availability, zones |
| **Flota** | Vehículos de una zona por batería, la más baja primero, con km y viajes desde el último taller. Permite abrir una orden a mano | telemetry, maintenance, zones |

Solo muestra los botones que la máquina de estados permite en cada momento. El servicio vuelve a comprobarlo: si otro técnico se adelanta, responde 409 y la app lo muestra.

## Entrar

Hasta que el bloque A tenga el login de `identity`, se pega un JWT con rol `maintenance`:

```bash
python tools/dev-token/make_token.py maintenance usr-tecnico-01
```

El `sub` del token es el técnico (`usr-tecnico-01`). El token se guarda en `sessionStorage`: se borra al cerrar la pestaña. Si un servicio responde 401 o el token caduca, vuelve a la pantalla de entrada.

## Cómo habla con los servicios

El navegador solo habla con un origen. nginx (en Docker) o Vite (en desarrollo) reenvían `/api/<servicio>/...` a cada microservicio, así que **no hace falta CORS** en los servicios:

```
navegador ──► nginx :8090 ──► /api/maintenance/*  → maintenance:8080
                          ├─► /api/relocation/*   → relocation:8080
                          ├─► /api/telemetry/*    → telemetry:8080
                          ├─► /api/availability/* → availability:8080
                          └─► /api/zones/*        → zones:8080
```

Lo que cumple de `AGENTS.md`:

- **Timeout de 3 s y reintentos con backoff exponencial y jitter** (6.4): `src/infrastructure/httpClient.ts`. Solo se reintentan los fallos transitorios (red, 408, 429, 5xx).
- **`X-Correlation-Id`** en cada petición (6.1). Los errores muestran el `correlationId` para buscar la petición en los logs.
- **`Idempotency-Key`** en cada POST (5.5): `src/application/idempotentActions.ts`. Si una acción falla por la red y el técnico la repite, se reutiliza la misma clave, así que el servicio no la aplica dos veces.
- **Errores RFC 7807** (3.1): se leen `type`, `detail`, `errors` y `correlationId`.
- **Hexagonal** (4): `domain/` (órdenes, máquinas de estados y sesión), `application/` (casos de uso y puertos), `infrastructure/` (HTTP y almacenamiento) e `interfaces/ui/` (vistas). `main.ts` conecta las piezas por constructor.
- **Sin XSS**: los textos de los servicios siempre se pintan como texto (`src/interfaces/ui/dom.ts`), y nginx manda una `Content-Security-Policy` estricta.

## Desarrollo

Necesita Node 22. Si no lo tienes instalado, todo funciona con Docker.

```bash
cd apps/maintenance-app
npm install
npm test            # 40 tests: dominio, casos de uso, cliente HTTP y DOM
npm run dev         # http://localhost:5173, con los servicios de docker compose en sus puertos
npm run build       # comprueba los tipos y genera dist/
```

Sin Node, con Docker:

```bash
docker run --rm -v "$PWD/apps/maintenance-app:/app" -w /app node:22.11.0-alpine sh -c "npm ci && npm test"
```

La imagen Docker también ejecuta los tests al construirse: si uno falla, la imagen no se crea.

## En AWS

La imagen es la misma. nginx resuelve el nombre de cada servicio (`maintenance`, `relocation`…) en cada petición, no solo al arrancar: si un servicio se reinicia y cambia de IP, la app sigue funcionando. En ECS solo hay que:

- conseguir que esos nombres se resuelvan, por ejemplo con Service Connect o Cloud Map;
- pasar `DNS_RESOLVER` con el DNS de la VPC (`169.254.169.253`). En Docker vale `127.0.0.11`.

Lo configura el bloque D.
