#!/usr/bin/env bash
set -euo pipefail

usage() {
  cat <<'EOF'
Usage:
  scripts/compute_spki_pin.sh --host <hostname[:port]>
  scripts/compute_spki_pin.sh --cert <path-to-pem-cert>

Extracts the RFC 7469 SHA-256 SubjectPublicKeyInfo (SPKI) pin formatted as
`sha256/<base64>` for MESHLINK_TLS_PIN_PRIMARY / MESHLINK_TLS_PIN_BACKUP.
EOF
}

if [ "$#" -eq 0 ]; then
  usage
  exit 1
fi

MODE=""
TARGET=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    -h|--help)
      usage
      exit 0
      ;;
    --host)
      MODE="host"
      TARGET="${2:-}"
      shift 2
      ;;
    --cert)
      MODE="cert"
      TARGET="${2:-}"
      shift 2
      ;;
    *)
      echo "ERROR: Unknown argument: $1" >&2
      usage >&2
      exit 1
      ;;
  esac
done

if [ -z "$MODE" ] || [ -z "$TARGET" ]; then
  echo "ERROR: Missing target value." >&2
  usage >&2
  exit 1
fi

if ! command -v openssl >/dev/null 2>&1; then
  echo "ERROR: openssl is required to compute SPKI pins." >&2
  exit 1
fi

if [ "$MODE" = "host" ]; then
  HOSTPORT="$TARGET"
  case "$HOSTPORT" in
    *:*) ;;
    *) HOSTPORT="${HOSTPORT}:443" ;;
  esac
  SNI_HOST="${HOSTPORT%%:*}"
  PIN=$(
    openssl s_client -servername "$SNI_HOST" -connect "$HOSTPORT" </dev/null 2>/dev/null \
      | openssl x509 -pubkey -noout \
      | openssl pkey -pubin -outform der \
      | openssl dgst -sha256 -binary \
      | openssl base64 -A
  )
  echo "MESHLINK_TLS_HOST=$SNI_HOST"
  echo "sha256/$PIN"
else
  if [ ! -f "$TARGET" ]; then
    echo "ERROR: Certificate file not found: $TARGET" >&2
    exit 1
  fi
  PIN=$(
    openssl x509 -in "$TARGET" -pubkey -noout \
      | openssl pkey -pubin -outform der \
      | openssl dgst -sha256 -binary \
      | openssl base64 -A
  )
  echo "sha256/$PIN"
fi
