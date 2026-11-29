# syntax=docker/dockerfile:1.7
FROM maven:3.9.12-eclipse-temurin-21@sha256:c3c9d3ac4ce8431a3995c0318b8d390f448e693dd4fabc16e9b68d2e1f3d7b46 AS build
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre-noble@sha256:54999a956a8bf8be9af0052790a6a832bf91a62fad3199fd194c3cc28057fc62 AS runtime
ARG BIZAGENT_RELEASE
RUN test -n "$BIZAGENT_RELEASE" && groupadd --gid 10001 bizagent && useradd --uid 10001 --gid 10001 --no-create-home bizagent
ENV BIZAGENT_DEPLOYMENT_RELEASE=$BIZAGENT_RELEASE
WORKDIR /app
COPY --from=build --chown=10001:10001 /src/bizagent-bootstrap/target/bizagent-bootstrap-0.1.0-SNAPSHOT.jar /app/bizagent.jar
USER 10001:10001
ENTRYPOINT ["java", "-XX:ActiveProcessorCount=2", "-Xms128m", "-Xmx512m", "-jar", "/app/bizagent.jar"]
