FROM eclipse-temurin:27-jdk AS build
WORKDIR /workspace
RUN apt-get update && apt-get install -y --no-install-recommends curl unzip \
    && rm -rf /var/lib/apt/lists/*
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY rag-services/shared-libs-and-api/pom.xml rag-services/shared-libs-and-api/pom.xml
COPY rag-services/file-service/pom.xml rag-services/file-service/pom.xml
COPY rag-services/rag-service/pom.xml rag-services/rag-service/pom.xml
RUN chmod +x mvnw
COPY rag-services/shared-libs-and-api/src rag-services/shared-libs-and-api/src
COPY rag-services/file-service/src rag-services/file-service/src
COPY rag-services/rag-service/src rag-services/rag-service/src
RUN ./mvnw -pl rag-services/rag-service -am -DskipTests package

FROM eclipse-temurin:27-jre
RUN apt-get update && apt-get install -y --no-install-recommends \
    curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /workspace/rag-services/rag-service/target/rag-service-*.jar /app/app.jar
USER 10001
ENTRYPOINT ["java", "-jar", "app.jar"]
