# App de mantenimiento: se compila con Node y se sirve con nginx, que además hace de proxy hacia los servicios.
#   docker build -t urbanmove-maintenance-app apps/maintenance-app

# --- 1. Compilación -----------------------------------------------------------
FROM node:26-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
# Los tests no se ejecutan aquí: los ejecuta la CI (apps.yml).
RUN npm run build

# --- 2. Ejecución -------------------------------------------------------------
FROM nginx:1.30-alpine3.24
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 80
HEALTHCHECK --interval=15s --timeout=3s --start-period=10s --retries=3 \
  CMD wget -qO- http://127.0.0.1/health > /dev/null || exit 1
