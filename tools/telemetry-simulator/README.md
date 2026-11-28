# telemetry-simulator

Bloque B. Hace que la flota "viva" en local: cada pocos segundos envía al servicio **telemetry** una lectura de cada uno de los 100 vehículos (batería, posición GPS y kilómetros), usando `POST /telemetry/readings`.

Con él, la demo funciona sola:

```
simulador ──► telemetry ──(batería < 15 %)──► VehicleBatteryLow ──► Lambda maintenance-detection ──► orden en maintenance
    ▲                                                                                                       │
    └──────────── el técnico devuelve el vehículo al servicio ◄── VehicleReturnedToService ◄─────────────────┘
                  (telemetry anota lastServiceAt y el simulador lo ve: vuelve con la batería al 100 %)
```

## Qué simula

- **Circular:** en cada paso, un 30 % de la flota circula durante el tiempo simulado del paso (10 min por defecto). Un patinete va a 18 km/h y gasta 1,2 puntos de batería por km; una bici va a 15 km/h y gasta 0,6. Nunca salen de su zona.
- **Estar parado:** gasta muy poco (0,2 puntos por hora).
- **Anomalías** (patrón Strategy, interfaz `Anomaly`): `BatteryCellFailure` hace caer la batería de golpe entre 40 y 70 puntos. Para añadir otra, se crea una clase nueva sin tocar el bucle.
- **Sigue a telemetry:**
  - al arrancar, retoma lo que telemetry ya sabe (kilómetros, batería, zona y posición), así que los kilómetros nunca bajan entre ejecuciones;
  - en cada paso comprueba si un vehículo ha cambiado de zona (recolocación) o ha pasado por el taller (`lastServiceAt`), y en ese caso lo mueve o lo recarga.

## Cómo se ejecuta

Con el `docker compose` levantado:

```bash
# Opción 1: como contenedor (recomendado para la demo)
docker compose --profile demo up -d telemetry-simulator
docker compose logs -f telemetry-simulator
docker compose --profile demo stop telemetry-simulator

# Opción 2: desde la terminal (lee JWT_SECRET del .env de la raíz)
cd tools && mvn -q -pl telemetry-simulator -am package -DskipTests && cd ..
java -jar tools/telemetry-simulator/target/telemetry-simulator.jar --ticks=20 --interval-ms=1000
```

Cada paso imprime un resumen, por ejemplo:

```
paso 4: 100 lecturas, 3 anomalías, 0 vuelven del taller cargados -> {APPLIED=97, BATTERY_LOW_REPORTED=3}
```

## Opciones

Se pasan como `--nombre=valor` o con la variable de entorno equivalente.

| Opción | Variable | Por defecto | Para qué |
|---|---|---|---|
| `--url` | `TELEMETRY_URL` | `http://localhost:8086` | Servicio telemetry |
| `--jwt-secret` | `JWT_SECRET` | el del `.env` | Firma del JWT de servicio (rol `admin`, provisional hasta que el bloque A defina las identidades de servicio) |
| `--interval-ms` | `INTERVAL_MS` | 5000 | Tiempo real entre pasos |
| `--minutes-per-tick` | `MINUTES_PER_TICK` | 10 | Tiempo simulado en cada paso (acelera la demo) |
| `--riding-share` | `RIDING_SHARE` | 0.3 | Parte de la flota que circula en cada paso |
| `--anomaly-rate` | `ANOMALY_RATE` | 0.002 | Probabilidad de fallo de batería por vehículo y paso |
| `--ticks` | `TICKS` | 0 (sin fin) | Número de pasos |
| `--seed` | `SEED` | 42 | Semilla aleatoria, para repetir la misma simulación |
| `--fleet`, `--zones` | `FLEET_FILE`, `ZONES_FILE` | las semillas incluidas | Otra flota u otras zonas (mismo formato que las semillas de los servicios) |

## Fiabilidad

- Cada llamada tiene un timeout de 3 s y hasta 3 intentos con espera exponencial y jitter (`HttpCaller`).
- Las lecturas van en lotes de 100, el máximo del contrato.
- Si un paso falla (por ejemplo, telemetry está caído), se avisa y se intenta de nuevo en el paso siguiente.
- Reenviar lecturas no causa efectos repetidos: telemetry ignora las que no son posteriores a la última (`OUT_OF_ORDER`).
