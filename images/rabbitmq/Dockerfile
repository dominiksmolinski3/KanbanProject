# checkov:skip=CKV_DOCKER_2: the broker's probes are declared on its container app, which ignores HEALTHCHECK
FROM rabbitmq:4-alpine@sha256:8080b109cf21c965a4bc0015e93b1b64c07f435b1586a959990f7de742934b43

# The workflow passes the date, or the registry cache replays an older upgrade and the rebuild fixes nothing.
ARG APK_UPGRADE_DATE
RUN apk upgrade --no-cache
USER 100:101
