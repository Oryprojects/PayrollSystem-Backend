# ── Build stage: Maven + JDK 17 ──────────────────────────────────────────────
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
# Cache dependencies first (re-resolved only when pom.xml changes)
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q clean package -DskipTests

# ── Runtime stage: slim JRE ──────────────────────────────────────────────────
FROM eclipse-temurin:17-jre-jammy
WORKDIR /app
# curl is used by the docker-compose healthcheck against /actuator/health
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
COPY --from=build /build/target/ofps-backend-*.jar app.jar
EXPOSE 8080
# Secrets/config come from the environment (see .env.example); never baked into the image.
ENTRYPOINT ["java", "-jar", "app.jar"]
