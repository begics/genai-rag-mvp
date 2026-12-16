# syntax=docker/dockerfile:1
FROM eclipse-temurin:27-jdk@sha256:aa7488aba88894cbf34bd8f278353741e7382aaa8e53599a21b74dde45bf5351 AS build
# The Maven wrapper checks the checksum of the .zip distribution; without unzip it downloads the
# .tar.gz instead and the check fails on a build with an empty cache.
RUN apt-get update && apt-get install -y --no-install-recommends unzip \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /workspace
# Empty unless the CI retry switches to the Maven Central mirror after an HTTP 429.
ARG MAVEN_ARGS=
ARG MVNW_REPOURL=
RUN apt-get update && apt-get install -y --no-install-recommends curl unzip \
    && rm -rf /var/lib/apt/lists/*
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
RUN chmod +x mvnw
COPY rag-services/shared-libs-and-api/src rag-services/shared-libs-and-api/src
COPY rag-services/shared-docling-client/src rag-services/shared-docling-client/src
COPY rag-services/shared-spring-common/src rag-services/shared-spring-common/src
COPY rag-services/rag-service/src rag-services/rag-service/src
RUN --mount=type=cache,id=maven,sharing=locked,target=/root/.m2 \
    ./mvnw -pl rag-services/rag-service -am -DskipTests package \
    && cp rag-services/rag-service/target/rag-service-*.jar /workspace/app.jar \
    && java -Djarmode=tools -jar /workspace/app.jar extract --layers --destination /workspace/extracted

FROM eclipse-temurin:27-jre@sha256:e75a6c838b4ae25e225bd1c3d9cec1e705a2f451ab766b14315b93882623267d
RUN apt-get update && apt-get install -y --no-install-recommends \
    curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /workspace/extracted/dependencies/ ./
COPY --from=build /workspace/extracted/spring-boot-loader/ ./
COPY --from=build /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build /workspace/extracted/application/ ./
COPY tests/evaluation-documents /app/evaluation-datasets/evaluation-documents
COPY tests/evaluation-cases /app/evaluation-datasets/evaluation-cases
COPY tests/rag-evaluation/src/test/resources/golden /app/evaluation-datasets/rag-evaluation/src/test/resources/golden
USER 10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
