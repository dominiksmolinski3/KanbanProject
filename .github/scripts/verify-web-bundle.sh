#!/usr/bin/env bash
# Checks that the JavaScript a site serves is the build Kanban CD signed.
#   verify-web-bundle.sh https://kanban.example ghcr.io/OWNER/kanbanproject-web@sha256:...
# The second argument is the image digest the site runs. Needs cosign, curl, jq and sha256sum.
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "usage: $0 SITE_URL IMAGE_REF_WITH_DIGEST" >&2
  exit 2
fi
site="${1%/}"
image="$2"
case "$image" in
  *@sha256:*) ;;
  *) echo "the image must be given by digest, not by tag: $image" >&2; exit 2 ;;
esac

owner="${image#ghcr.io/}"
owner="${owner%%/*}"
type="https://kanbanproject.pl/attestations/web-bundle/v1"

statement=$(cosign verify-attestation --type "$type" \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  --certificate-identity-regexp "^https://github\.com/${owner}/[^/]+/\.github/workflows/kanban-cd\.yml@refs/heads/main$" \
  "$image" | head -n 1 | jq -r '.payload' | base64 -d)

mismatches=0
checked=0
while IFS=$'\t' read -r path expected; do
  actual=$(curl --fail --silent --show-error --location "$site/$path" | sha256sum | cut -d' ' -f1)
  checked=$((checked + 1))
  if [ "$actual" != "$expected" ]; then
    echo "DIFFERS  $path  signed=$expected  served=$actual" >&2
    mismatches=$((mismatches + 1))
  fi
done < <(printf '%s' "$statement" | jq -r '.predicate.files | to_entries[] | [.key, .value] | @tsv')

if [ "$checked" -eq 0 ]; then
  echo "the attestation lists no files" >&2
  exit 1
fi
if [ "$mismatches" -ne 0 ]; then
  echo "$mismatches of $checked files differ from what $image was signed with" >&2
  exit 1
fi
echo "all $checked files match the signed build of $image"
