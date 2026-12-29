FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build

COPY pom.xml .
COPY core-domain/pom.xml core-domain/pom.xml
COPY orchestrator-app/pom.xml orchestrator-app/pom.xml
COPY psp-simulator/pom.xml psp-simulator/pom.xml

COPY core-domain/src/main core-domain/src/main
COPY orchestrator-app/src/main orchestrator-app/src/main

RUN mvn -q -B -Dmaven.test.skip=true -pl orchestrator-app -am package

FROM eclipse-temurin:21-jre
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /build/orchestrator-app/target/orchestrator-app-0.1.0.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
