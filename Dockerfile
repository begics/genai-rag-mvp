FROM eclipse-temurin:27-jdk AS build
WORKDIR /workspace
RUN apt-get update && apt-get install -y --no-install-recommends curl unzip \
    && rm -rf /var/lib/apt/lists/*
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY contract/pom.xml contract/pom.xml
COPY file-service/pom.xml file-service/pom.xml
COPY rag-service/pom.xml rag-service/pom.xml
RUN chmod +x mvnw
COPY contract/src contract/src
COPY file-service/src file-service/src
COPY rag-service/src rag-service/src
RUN ./mvnw -pl rag-service -am -DskipTests package

FROM eclipse-temurin:27-jre
RUN apt-get update && apt-get install -y --no-install-recommends \
    curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /workspace/rag-service/target/rag-service-*.jar /app/app.jar
USER 10001
ENTRYPOINT ["java", "-jar", "app.jar"]
