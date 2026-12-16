# syntax=docker/dockerfile:1
FROM eclipse-temurin:27-jdk@sha256:efb718e704212897cae823d91ac5cc9ce4597419c39449299faee2eadbc8294a AS build
RUN apt-get update && apt-get install -y --no-install-recommends unzip \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /workspace
# Empty unless the CI retry switches to the Maven Central mirror after an HTTP 429.
ARG MAVEN_ARGS=
ARG MVNW_REPOURL=
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY rag-services/shared-libs-and-api/pom.xml rag-services/shared-libs-and-api/pom.xml
COPY rag-services/shared-spring-common/pom.xml rag-services/shared-spring-common/pom.xml
COPY rag-services/shared-docling-client/pom.xml rag-services/shared-docling-client/pom.xml
COPY rag-services/security-service/pom.xml rag-services/security-service/pom.xml
COPY rag-services/rag-service/pom.xml rag-services/rag-service/pom.xml
COPY rag-services/quality-agent/pom.xml rag-services/quality-agent/pom.xml
COPY rag-services/extractor-service/pom.xml rag-services/extractor-service/pom.xml
COPY tests/rag-evaluation/pom.xml tests/rag-evaluation/pom.xml
COPY rag-services/shared-spring-common/src rag-services/shared-spring-common/src
COPY rag-services/security-service/src rag-services/security-service/src
RUN chmod +x mvnw \
    && ./mvnw -pl rag-services/security-service -am -Dmaven.test.skip=true package \
    && cp rag-services/security-service/target/security-service-*.jar /workspace/app.jar \
    && java -Djarmode=tools -jar /workspace/app.jar extract --layers --destination /workspace/extracted

FROM eclipse-temurin:27-jre@sha256:3c6bf5a5c6d9365435904811c1909a6e34a6a10e9244a77443eebc9291d4f0c7
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /workspace/extracted/dependencies/ ./
COPY --from=build /workspace/extracted/spring-boot-loader/ ./
COPY --from=build /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build /workspace/extracted/application/ ./
USER 10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
