# App de usuario: se compila con Node y se sirve con nginx, que además hace de proxy hacia los servicios.
#   docker build -t urbanmove-user-app apps/user-app

# --- 1. Compilación (y tests) ---------------------------------------------------
FROM node:22.11.0-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
# Los tests de contrato no van aquí: leen docs/, que queda fuera del contexto. Los ejecuta la CI (apps.yml).
RUN npm test && npm run build

# --- 2. Ejecución -------------------------------------------------------------
FROM nginx:1.27.3-alpine
# Valores para Docker, donde el nombre del servicio basta. nginx pregunta directamente al DNS, sin dominios de búsqueda
# ni /etc/hosts, así que en ECS hacen falta el DNS de la VPC (p. ej. 169.254.169.253) y el dominio completo de Cloud Map,
# con su punto inicial (p. ej. .urbanmove.local).
ENV DNS_RESOLVER=127.0.0.11 \
    SERVICE_DOMAIN=
COPY nginx.conf /etc/nginx/templates/default.conf.template
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 80
HEALTHCHECK --interval=15s --timeout=3s --start-period=10s --retries=3 \
  CMD wget -qO- http://127.0.0.1/health > /dev/null || exit 1
