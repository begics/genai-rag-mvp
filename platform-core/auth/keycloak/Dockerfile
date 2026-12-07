FROM quay.io/keycloak/keycloak:26.8@sha256:7e66a96e4739239070aeaf72e4c5decf0f7f682cfc725b9f7ea2b336eaba38b3 AS keycloak

FROM eclipse-temurin:27-jdk@sha256:efb718e704212897cae823d91ac5cc9ce4597419c39449299faee2eadbc8294a AS build
COPY --from=keycloak /opt/keycloak/lib/lib/main/ /keycloak-libs/
COPY platform-core/auth/keycloak/provider/ /provider/
RUN mkdir -p /classes && \
    javac --release 21 -cp '/keycloak-libs/*' -d /classes \
      /provider/src/com/begics/keycloak/AuthenticationOriginMapper.java && \
    javac --release 21 -cp '/classes:/keycloak-libs/*' -d /test-classes \
      /provider/test/com/begics/keycloak/AuthenticationOriginMapperTest.java && \
    java -cp '/test-classes:/classes:/keycloak-libs/*' com.begics.keycloak.AuthenticationOriginMapperTest && \
    cp -R /provider/META-INF /classes/ && \
    jar cf /rag-authentication-origin.jar -C /classes .

FROM keycloak
COPY --from=build /rag-authentication-origin.jar /opt/keycloak/providers/
