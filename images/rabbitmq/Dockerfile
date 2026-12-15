# checkov:skip=CKV_DOCKER_2: the broker's probes are declared on its container app, which ignores HEALTHCHECK
FROM rabbitmq:4-alpine@sha256:d5aafae5312c1a3dbc7db847059c98169d9c4cf5c20e4ba6a84797cfc7839b37

# The workflow passes the date, or the registry cache replays an older upgrade and the rebuild fixes nothing.
ARG APK_UPGRADE_DATE
RUN apk upgrade --no-cache
USER 100:101
