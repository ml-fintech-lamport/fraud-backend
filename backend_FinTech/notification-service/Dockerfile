FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml ./
COPY libraries/fraud-consumer-support libraries/fraud-consumer-support
COPY backend_FinTech/audit-service/pom.xml backend_FinTech/audit-service/pom.xml
COPY backend_FinTech/notification-service/pom.xml backend_FinTech/notification-service/pom.xml
COPY backend_FinTech/auth-service/pom.xml backend_FinTech/auth-service/pom.xml
COPY backend_FinTech/customer-service/pom.xml backend_FinTech/customer-service/pom.xml
COPY backend_FinTech/api-gateway/pom.xml backend_FinTech/api-gateway/pom.xml
COPY libraries/fraud-outbox/pom.xml libraries/fraud-outbox/pom.xml
COPY services/transaction-service/pom.xml services/transaction-service/pom.xml
COPY services/risk-management-service/pom.xml services/risk-management-service/pom.xml
COPY backend_FinTech/notification-service/src backend_FinTech/notification-service/src
RUN mvn -B -pl backend_FinTech/notification-service -am package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /workspace/backend_FinTech/notification-service/target/notification-service-0.1.0-SNAPSHOT.jar app.jar
USER 10001:10001
EXPOSE 8086
ENTRYPOINT ["java", "-jar", "app.jar"]
