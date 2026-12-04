# Monitoring VM: hybrid TLS support and PKI rotation

Assessment and rotation plan for one of the tasks left in #816: the monitoring VM's nginx/OpenSSL
stack and its private ECDSA CA. Everything below is from the repository state (Ansible roles, the
deployment configuration); the live handshake (`openssl s_client -groups` from the VM) still needs
a converge run.

## The stack today

- **Ubuntu 24.04, nginx from `apt`** (`roles/edge_proxy`). Ubuntu 24.04 ships OpenSSL 3.0.x, and
  X25519MLKEM768 needs OpenSSL ≥ 3.5 — so **the VM's nginx cannot offer the hybrid group today**.
  The site (`prometheus.conf.j2`) sets `ssl_protocols TLSv1.2 TLSv1.3` and no `ssl_ecdh_curve`, so
  the group list is OpenSSL's default.
- **Private PKI** (`roles/tls_material`): a secp384r1 CA ("created once and never replaced", because
  the clients pin it) and a secp256r1 server leaf with SANs `IP:<private ip>, IP:127.0.0.1`, renewed
  automatically every 397 days with a 30-day window. Two clients trust the CA: the API pushes OTLP
  metrics over TLS with Basic auth (`OTLP_METRICS_CA_PEM` →
  `spring.ssl.bundle.pem.monitoring.truststore.certificate`) and Grafana queries the read
  endpoints. Both mount the same `MONITORING-CA-CERT` Key Vault secret as their CA.
- **Outward probes** run through blackbox_exporter 0.29.1 from Debian trixie packages. It is built
  with Go 1.24+, where `crypto/tls` enables X25519MLKEM768 by default, so the VM's probes of Azure
  endpoints already negotiate hybrid wherever Azure supports it.

## Hybrid TLS on the VM

The VM is a private push endpoint, not a public origin, so this is lower urgency than the web
ingress — but the inward legs (API and Grafana → nginx) are the only TLS termination the VM does,
and both ends of each leg would have to offer the group for the handshake to use it. The JDK 25
client side already does (#825). For the server side the options are:

1. **Containerized nginx with OpenSSL ≥ 3.5** (recommended when we act). The repo already treats
   Debian trixie binaries as an accepted supply (the Prometheus stack deb packages), and the web
   container is the precedent for running nginx in a container. Pin an image the way
   `frontend/nginx` pins its base, and add `ssl_ecdh_curve X25519MLKEM768:X25519:prime256v1;` to
   `prometheus.conf.j2`, mirroring the web proxy's `proxy_ssl_conf_command Groups` preference.
2. **Wait for the distro.** Ubuntu 24.04 stays on OpenSSL 3.0 for its life; the apt nginx never
   gains hybrid on this LTS. Only a distribution upgrade (26.04) changes that.
3. **Compile or backport nginx against OpenSSL 3.5.** More supply-chain surface than a pinned
   container; not worth it for a single endpoint.

Until then the VM terminates TLS with classical ECDHE; recorded push traffic is decryptable by a
Shor attacker. The data is OTLP metrics, not messages, so the exposure is metadata, not content.

## CA and leaf rotation

The leaf rotates itself. The CA does not, and the comment in `main.yml` is accurate: the API pins
exactly one CA PEM, and the role overwrites `MONITORING-CA-CERT` whenever the local `ca.crt`
differs — so "rotate the CA" today means breaking the push. The plan:

1. **Role support for a second CA.** Let `tls_material` generate `ca2.key`/`ca2.crt` alongside the
   original (never deleting the original until step 4), and sign the leaf from a configurable
   `monitoring_active_ca`. Keep secp384r1 for now: PKI-wide post-quantum certificates are not
   verifiable by the shipped JDK/TLS stack (JEP 527 covers hybrid key exchange, not ML-DSA
   certificates), and the CA signature does not protect recorded traffic — the ephemeral ECDHE
   does. The CA's job is authorization, and rolling it breaks key compromise, which this enables.
2. **Overlap the trust.** Publish a bundle: change the Key Vault write to store `ca.crt + ca2.crt`
   (one PEM with both roots). Spring Boot's PEM trust bundles and Grafana's CA setting both parse
   every certificate in the string, so both clients trust both roots without a code change.
   Converge the VM, verify the push and the Grafana queries still flow
   (`observability/assert-prometheus.mjs` is the pattern to reuse).
3. **Serve the new leaf.** Point the leaf's `ownca` at `ca2` and converge; both clients accept the
   new chain through the bundle from step 2.
4. **Retire the old root.** After the old leaf expires plus a safety margin, write only `ca2.crt`
   to the secret, archive the old CA material off the VM, and converge once more.
5. **Record the ceremony.** SSH is masked on the VM (Run Command only), so every step is a converge
   of `ansible/site.yml` through `monitoring-converge.yml`; the rotation is entirely
   repository-driven and reviewable.

No change to `OtlpPushEnvironmentPostProcessor` or the Grafana configuration is needed: a single
PEM containing both roots is enough for either client. The CA comment in
`tls_material/tasks/main.yml` should be updated when step 1 lands.
