# ---- build ----------------------------------------------------------------
# Runs on the build machine's own CPU even when building for another one
# (docker buildx --platform linux/arm64): the jar is the same everywhere,
# so only the small runtime stage below runs under emulation.
FROM --platform=$BUILDPLATFORM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B package -DskipTests

# ---- run ------------------------------------------------------------------
FROM eclipse-temurin:25-jre
# curl for container health checks (docker compose, ECS)
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /src/target/*.jar app.jar
USER 1000
EXPOSE 8080
# Everything environment-specific is injected as env vars, e.g.
#   APP_DYNAMODB_TABLE, APP_DYNAMODB_ENDPOINT (DynamoDB Local only), APP_INSTANCE_ID
HEALTHCHECK --interval=10s --timeout=3s --start-period=30s --retries=3 \
  CMD curl -fs http://localhost:8080/actuator/health/liveness || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
