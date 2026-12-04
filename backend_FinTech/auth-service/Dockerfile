FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml ./
COPY libraries/fraud-consumer-support/pom.xml libraries/fraud-consumer-support/pom.xml
COPY backend_FinTech/audit-service/pom.xml backend_FinTech/audit-service/pom.xml
COPY backend_FinTech/notification-service/pom.xml backend_FinTech/notification-service/pom.xml
COPY backend_FinTech/auth-service/pom.xml backend_FinTech/auth-service/pom.xml
COPY backend_FinTech/customer-service/pom.xml backend_FinTech/customer-service/pom.xml
COPY backend_FinTech/api-gateway/pom.xml backend_FinTech/api-gateway/pom.xml
COPY libraries/fraud-outbox libraries/fraud-outbox
COPY services/transaction-service/pom.xml services/transaction-service/pom.xml
COPY services/risk-management-service/pom.xml services/risk-management-service/pom.xml
COPY backend_FinTech/auth-service/src backend_FinTech/auth-service/src
RUN mvn -B -pl backend_FinTech/auth-service -am package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && useradd --system --uid 10001 appuser
COPY --from=build /workspace/backend_FinTech/auth-service/target/auth-service-0.0.1-SNAPSHOT.jar app.jar
USER appuser
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
EXPOSE 8084
HEALTHCHECK --interval=15s --timeout=3s --start-period=40s --retries=3 \
  CMD curl -fs http://localhost:8084/actuator/health/liveness || exit 1
ENTRYPOINT ["java","-jar","/app/app.jar"]
