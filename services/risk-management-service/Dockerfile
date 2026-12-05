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
COPY services/risk-management-service/src services/risk-management-service/src
RUN mvn -B -pl services/risk-management-service -am package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /workspace/services/risk-management-service/target/risk-management-service-0.1.0-SNAPSHOT.jar app.jar
USER 10001:10001
EXPOSE 8082
ENTRYPOINT ["java", "-jar", "app.jar"]
