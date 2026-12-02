# syntax=docker/dockerfile:1
FROM eclipse-temurin:27-jdk AS build
WORKDIR /workspace
RUN apt-get update && apt-get install -y --no-install-recommends curl unzip \
    && rm -rf /var/lib/apt/lists/*
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY rag-services/shared-libs-and-api/pom.xml rag-services/shared-libs-and-api/pom.xml
COPY rag-services/shared-spring-common/pom.xml rag-services/shared-spring-common/pom.xml
COPY rag-services/document-store-service/pom.xml rag-services/document-store-service/pom.xml
COPY rag-services/file-service/pom.xml rag-services/file-service/pom.xml
COPY rag-services/rag-service/pom.xml rag-services/rag-service/pom.xml
COPY tests/rag-evaluation/pom.xml tests/rag-evaluation/pom.xml
RUN chmod +x mvnw
COPY rag-services/shared-libs-and-api/src rag-services/shared-libs-and-api/src
COPY rag-services/shared-spring-common/src rag-services/shared-spring-common/src
COPY rag-services/document-store-service/src rag-services/document-store-service/src
COPY rag-services/file-service/src rag-services/file-service/src
COPY rag-services/rag-service/src rag-services/rag-service/src
RUN --mount=type=cache,id=maven,sharing=locked,target=/root/.m2 \
    ./mvnw -pl rag-services/document-store-service -am -DskipTests package \
    && /bin/bash -c "cp rag-services/document-store-service/target/document-store-service-*-exec.jar /workspace/app.jar" \
    && java -Djarmode=tools -jar /workspace/app.jar extract --layers --destination /workspace/extracted

FROM eclipse-temurin:27-jre
RUN apt-get update && apt-get install -y --no-install-recommends \
    curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /workspace/extracted/dependencies/ ./
COPY --from=build /workspace/extracted/spring-boot-loader/ ./
COPY --from=build /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build /workspace/extracted/application/ ./
USER 10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
