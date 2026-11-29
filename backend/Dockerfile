# Multi-arch (amd64 / arm64) image for Oracle Always Free ARM or x86.
FROM eclipse-temurin:21-jdk-jammy AS build
WORKDIR /workspace
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle ./gradle
COPY src ./src
RUN chmod +x gradlew && ./gradlew bootJar --no-daemon -q

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
RUN useradd --system --create-home --uid 10001 trading
COPY --from=build /workspace/build/libs/*.jar /app/app.jar
USER trading
ENV SERVER_ADDRESS=0.0.0.0 \
    SERVER_PORT=8080 \
    TRADING_ENVIRONMENT=DEMO \
    TRADING_OPERATIONAL_STATE=OBSERVATION \
    TRADING_BROKER_ENABLED=false \
    TRADING_BROKER_BASE_URL=
EXPOSE 8080
ENTRYPOINT ["java","-XX:MaxRAMPercentage=75.0","-jar","/app/app.jar"]
