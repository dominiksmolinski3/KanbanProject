FROM grafana/grafana:13.4.1@sha256:5733544633c2af3000acf7cb689848aaa9a87f8562d15e3f27b3f0f1341263a7

USER 0
# CD passes the date, or the registry cache replays yesterday's upgrade and the sweep fixes nothing.
ARG APK_UPGRADE_DATE
RUN apk upgrade --no-cache \
 && find /usr/share/grafana/data/plugins-bundled -mindepth 1 -maxdepth 1 ! -name prometheus ! -name canvas ! -name grafana-azure-monitor-datasource -exec rm -rf {} +
USER 472

COPY --chown=472:0 dashboards.yml /etc/grafana/provisioning/dashboards/kanban.yml
COPY --chown=472:0 dashboards/ /etc/grafana/dashboards/
COPY --chown=472:0 azure/dashboards/ /etc/grafana/dashboards/azure/
COPY --chown=472:0 azure/datasources.yml /etc/grafana/provisioning/datasources/azure.yml

RUN set -eu; \
    types=$(sed -n 's/^ *type: *//p' /etc/grafana/provisioning/datasources/azure.yml | tr -d '\r'); \
    [ -n "$types" ]; \
    for type in $types; do \
      [ -f "/usr/share/grafana/data/plugins-bundled/$type/plugin.json" ] || { echo "no plugin for data source $type" >&2; exit 1; }; \
    done

ENV GF_ANALYTICS_REPORTING_ENABLED=false \
    GF_ANALYTICS_CHECK_FOR_UPDATES=false \
    GF_AUTH_ANONYMOUS_ENABLED=false \
    GF_AUTH_DISABLE_LOGIN_FORM=true \
    GF_AUTH_OAUTH_AUTO_LOGIN=true \
    GF_PLUGINS_PREINSTALL_DISABLED=true \
    GF_USERS_ALLOW_SIGN_UP=false

EXPOSE 3000

HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
  CMD ["wget", "--quiet", "--tries=1", "--spider", "http://127.0.0.1:3000/api/health"]
