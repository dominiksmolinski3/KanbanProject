FROM eclipse-temurin:25-jdk-noble@sha256:e1a6ad3d4280bd8c0e501c240b51c85534caf2322a2ae9156fc64ed263f3892f AS backend-build
WORKDIR /build

# mvnw checks distributionSha256Sum against the .zip, and without unzip it fetches the .tar.gz instead.
# hadolint ignore=DL3008
RUN apt-get update \
 && apt-get install -y --no-install-recommends unzip curl \
 && rm -rf /var/lib/apt/lists/*

ARG AGENT_VERSION=3.7.10
ARG AGENT_SHA256=93a70c8f5d364c7e777f6c4d1b235dba91aef8448bd3fa94359f1d7f3e2eb0ec
RUN set -eu; \
    path=com/microsoft/azure/applicationinsights-agent/$AGENT_VERSION/applicationinsights-agent-$AGENT_VERSION.jar; \
    for repo in https://repo1.maven.org/maven2 https://maven-central.storage-download.googleapis.com/maven2; do \
      if curl -fsSL --retry 3 --retry-all-errors -o applicationinsights-agent.jar "$repo/$path" \
        && printf '%s  %s\n' "$AGENT_SHA256" applicationinsights-agent.jar > agent.sha256 \
        && sha256sum -c agent.sha256; then exit 0; fi; \
    done; \
    echo "no repository served the agent jar with the pinned checksum" >&2; exit 1

COPY pom.xml ./
COPY mvnw ./
COPY .mvn ./.mvn/
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw
RUN set -eu; \
    for repo in https://repo1.maven.org/maven2 https://maven-central.storage-download.googleapis.com/maven2; do \
      if MVNW_REPOURL="$repo" ./mvnw --batch-mode --quiet dependency:go-offline; then exit 0; fi; \
      sleep 3; \
    done; \
    ./mvnw --batch-mode --quiet dependency:go-offline

COPY src ./src/

RUN ./mvnw package -Dmaven.test.skip=true \
 && mv target/*.jar app.jar \
 && java -Djarmode=tools -jar app.jar extract --layers --destination extracted

FROM eclipse-temurin:25-jre-noble@sha256:22979b66470fe2b26bfe2716793388ddcc131cc6965772f1d0383c8154138fdd
WORKDIR /app

# CD passes the date, or the registry cache replays yesterday's upgrade and the sweep fixes nothing.
ARG APT_UPGRADE_DATE
RUN apt-get update \
 && apt-get upgrade -y --no-install-recommends \
 && rm -rf /var/lib/apt/lists/*

RUN groupadd --system --gid 10001 appuser \
 && useradd --system --uid 10001 --gid 10001 --no-create-home appuser

# Ordered from what changes least: a code change then rebuilds only the last, small layer.
COPY --from=backend-build --chown=10001:10001 /build/extracted/dependencies/ ./
COPY --from=backend-build --chown=10001:10001 /build/extracted/spring-boot-loader/ ./
COPY --from=backend-build --chown=10001:10001 /build/extracted/snapshot-dependencies/ ./
COPY --from=backend-build --chown=10001:10001 /build/extracted/application/ ./

COPY --from=backend-build --chown=10001:10001 /build/applicationinsights-agent.jar ./
COPY --chown=10001:10001 applicationinsights.json ./

USER 10001:10001

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --start-interval=2s --retries=3 CMD ["/bin/bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /actuator/health/readiness HTTP/1.1\\r\\nHost: localhost\\r\\nConnection: close\\r\\n\\r\\n' >&3 && grep -q '\"status\":\"UP\"' <&3"]

ENV JAVA_OPTS="-XX:MaxRAMPercentage=60.0"
ENTRYPOINT ["sh", "-c", "if [ -n \"$APPLICATIONINSIGHTS_CONNECTION_STRING\" ]; then AGENT=-javaagent:/app/applicationinsights-agent.jar; fi; exec java $AGENT $JAVA_OPTS -jar app.jar"]
