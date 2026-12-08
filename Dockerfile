# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw
COPY src/ src/
RUN ./mvnw -B -Daether.connector.requestTimeout=60000 -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre AS runtime
WORKDIR /app
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/application.jar"]

FROM runtime AS ci
COPY --from=jar --chown=10001:10001 /application.jar application.jar

FROM runtime AS local
COPY --from=build --chown=10001:10001 /workspace/target/application.jar application.jar
