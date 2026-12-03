#!/usr/bin/env bash
set -euo pipefail

web_image=${1:?pass the built web image}
api_image=${2:?pass the built API image}
fixture=$(mktemp -d)
web=
cleanup() {
  if [[ -n "$web" ]]; then docker rm -f "$web" >/dev/null; fi
  rm -rf "$fixture"
}
trap cleanup EXIT

openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -days 1 \
  -subj /CN=127.0.0.1 -addext 'subjectAltName=DNS:127.0.0.1,IP:127.0.0.1' \
  -keyout "$fixture/key" -out "$fixture/cert"
chmod 444 "$fixture/key" "$fixture/cert"

for group in X25519MLKEM768 X25519; do
  cat > "$fixture/origin.conf" <<EOF
server {
    listen 127.0.0.1:8443 ssl;
    ssl_certificate /etc/ssl/certs/ca-certificates.crt;
    ssl_certificate_key /tmp/origin.key;
    ssl_protocols TLSv1.3;
    ssl_ecdh_curve $group;
    return 200 "\$ssl_protocol \$ssl_curve";
}
EOF
  web=$(docker run -d --network none \
    -e API_UPSTREAM=https://127.0.0.1:8443 -e NGINX_LOCAL_RESOLVERS=127.0.0.1 \
    -v "$fixture/origin.conf:/etc/nginx/conf.d/origin.conf:ro" \
    -v "$fixture/cert:/etc/ssl/certs/ca-certificates.crt:ro" \
    -v "$fixture/key:/tmp/origin.key:ro" "$web_image")
  for _ in {1..20}; do
    if docker exec "$web" wget -qO /dev/null http://127.0.0.1:8080/healthz; then break; fi
    sleep 1
  done
  negotiated=$(docker exec "$web" wget -qO- http://127.0.0.1:8080/api/probe) || {
    docker logs "$web" >&2
    exit 1
  }
  echo "web proxy negotiated $negotiated"
  [[ "${negotiated^^}" == "TLSV1.3 $group" ]]

  docker run --rm --network "container:$web" --entrypoint keytool "$api_image" \
    -printcert -rfc -sslserver 127.0.0.1:8443 > "$fixture/peer.pem"
  openssl x509 -in "$fixture/peer.pem" -outform DER | cmp - <(openssl x509 -in "$fixture/cert" -outform DER)
  echo "API runtime negotiated TLSv1.3 $group"
  docker rm -f "$web" >/dev/null
  web=
done
