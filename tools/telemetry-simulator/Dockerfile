# Imagen del simulador de telemetría. Se construye desde la carpeta tools/ (contexto), porque necesita el pom padre:
#   docker build -f telemetry-simulator/Dockerfile tools/
# En docker compose va en el perfil "demo":  docker compose --profile demo up -d telemetry-simulator

# --- 1. Compilación -----------------------------------------------------------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml ./
COPY contract-validator/pom.xml contract-validator/
COPY synthetic-generator/pom.xml synthetic-generator/
COPY telemetry-simulator/pom.xml telemetry-simulator/
RUN mvn -q -B -pl telemetry-simulator -am dependency:go-offline

COPY telemetry-simulator/src telemetry-simulator/src
RUN mvn -q -B -pl telemetry-simulator -am -DskipTests package

# --- 2. Ejecución -------------------------------------------------------------
FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S app -G app
WORKDIR /app
COPY --from=build /build/telemetry-simulator/target/telemetry-simulator.jar app.jar
USER app
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
