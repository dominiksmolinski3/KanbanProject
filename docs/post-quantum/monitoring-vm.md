# Monitoring VM: hybrid TLS support and PKI rotation

The monitoring VM's part of #816: its nginx/OpenSSL stack and its private ECDSA CA. The assessment
below led to the changes in the `edge_proxy` and `tls_material` roles. Molecule tests them in CI.
Dev's VM has run them since 2 Jan 2027, and its live handshakes are under [Measured](#measured).

## The stack before

- **Ubuntu 24.04, nginx from `apt`.** Ubuntu 24.04 ships OpenSSL 3.0.x for its whole life, and
  X25519MLKEM768 needs OpenSSL ≥ 3.5, so the apt nginx could never offer the hybrid group. DHI's
  trixie nginx package was not an option either: it links against glibc 2.41, and Ubuntu 24.04 has 2.39.
- **Private PKI** (`roles/tls_material`): a secp384r1 CA ("created once and never replaced", because
  the clients pin it) and a secp256r1 server leaf with SANs `IP:<private ip>, IP:127.0.0.1`, renewed
  automatically every 397 days with a 30-day window. Two clients trust the CA: the API pushes OTLP
  metrics over TLS with Basic auth (`OTLP_METRICS_CA_PEM` →
  `spring.ssl.bundle.pem.monitoring.truststore.certificate`) and Grafana queries the read
  endpoints. Both read the same `MONITORING-CA-CERT` Key Vault secret.
- **Outward probes** run through blackbox_exporter 0.29.1 from Debian trixie packages, built with
  Go 1.24+, where `crypto/tls` enables X25519MLKEM768 by default. They already negotiate hybrid
  wherever Azure supports it.

## Hybrid TLS on the VM

`edge_proxy` removes the apt nginx and runs nginx under podman, as the `edge-proxy` systemd unit
(a quadlet in `/etc/containers/systemd`). The image is the `nginx:<version>-alpine@sha256:…` base
that `frontend/Dockerfile` pins. The role reads it from that file at converge time, so Dependabot's
weekly bump moves both proxies, and there is no second pin to forget. The image ships nginx built
against OpenSSL 3.5. The site adds `ssl_ecdh_curve X25519MLKEM768:X25519:prime256v1;`, the
server-side counterpart of the web proxy's `proxy_ssl_conf_command Groups`.

- The container uses the host network, so nginx still binds 443 and reaches Prometheus on
  `127.0.0.1:9090`. It mounts the site (`/etc/edge-proxy/conf.d`), the credentials
  (`/etc/edge-proxy/htpasswd`) and the PKI directory read-only.
- The image's nginx workers run as uid/gid 101 and read the credentials on every request, so the
  htpasswd files are `root:101`, mode `0640`. On Ubuntu, gid 101 is `messagebus`, and it can read
  the sha512-crypt hashes of the two random Key Vault passwords.
- The access log goes to stdout and from there to the journal (`journalctl -u edge-proxy`).
- `nginx -t` runs in a throwaway container with the same mounts before any reload. A config
  that would not load never reaches the running proxy.

Molecule checks the handshake from inside the container with curl (OpenSSL 3.5). Clients that offer
only X25519MLKEM768, only X25519 or only P-256 connect, and one offering only secp384r1 is refused,
which shows the explicit list is in force rather than OpenSSL's default. Both clients already offer
the hybrid group (JDK 25 since #825, Grafana through Go's default), so the inward legs are
hybrid as soon as the VM converges.

## CA and leaf rotation

`group_vars/all.yml` names the CAs and the one that signs the leaf:

```yaml
monitoring_cas: [ca]
monitoring_active_ca: ca
```

`tls_material` creates every listed CA that does not exist yet (`<name>.key`/`<name>.crt`; an
existing one is never replaced) and signs the leaf with `monitoring_active_ca`. It writes every
listed root, in order, to `pki/trust.pem`. That file is what goes into `MONITORING-CA-CERT`. The
module re-signs the leaf whenever its signature or issuer does not match the active CA, so
switching the active CA takes effect on the next converge. The keys stay secp384r1: the shipped
JDK cannot verify ML-DSA certificate chains (JEP 527 covers hybrid key exchange, not
certificates), and the CA's signature does not protect recorded traffic. The ephemeral key
exchange does that. What a rollover gives is recovery from a CA key compromise.

Each step is a pull request to `group_vars/all.yml`, applied by `monitoring-converge.yml`:

1. **Add the new root.** `monitoring_cas: [ca, ca2]` (still `monitoring_active_ca: ca`). The
   converge creates `ca2` and publishes a two-root PEM. A revision restart alone keeps the cached
   secret: re-set the Key Vault reference (`az containerapp secret set`) on the API and Grafana
   apps and restart them, or wait out the ~30-minute refresh. Then check that pushes and queries still flow
   (`observability/assert-prometheus.mjs` is the pattern). The API's PEM trust bundle takes every
   certificate in the string (`OtlpPushEnvironmentPostProcessorTest` pins this), and so does
   Grafana's `tlsCACert`.
2. **Serve the new leaf.** `monitoring_active_ca: ca2`. The converge re-signs `server.crt` with
   `ca2` and reloads nginx. Both clients accept it through the bundle from step 1.
3. **Retire the old root.** Once nothing still holds a leaf signed by the old root (it was
   replaced in step 2), set `monitoring_cas: [ca2]`. The secret then carries `ca2` alone. The
   old CA files stay on the data disk until someone removes them by Run Command.

Molecule converges the overlap state of step 2 (`[ca, ca2]`, active `ca2`). It checks that the
leaf's issuer is `ca2`, that the bundle holds both roots, and that every client check still passes
through it.

## Measured

On dev's VM on 2 Jan 2027, with an OpenSSL 3.5 client on the VM against `10.0.3.52:443`:

| Client offers | Result |
| --- | --- |
| X25519MLKEM768 and X25519 | TLS 1.3, X25519MLKEM768 |
| X25519MLKEM768 only | TLS 1.3, X25519MLKEM768 |
| X25519 only | TLS 1.3, X25519 |
| P-256 only | TLS 1.3, P-256 |
| P-384 only | refused |
| TLS 1.2 | accepted, X25519 |
| TLS 1.1 | refused |

## Still open

- The VM runs the raw nginx base, not the web image built on it (which also runs `apk upgrade`).
  `dependency-scan.yml` scans the built web image, not this base.
