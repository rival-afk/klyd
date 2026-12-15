#!/usr/bin/env sh
# Builds the static Android/ARM binary for the Redmi host.
set -eu
cd "$(dirname "$0")"

ARCH="${GOARCH:-arm}"
ARM="${GOARM:-7}"
OUT="dist/klyd-stats"

mkdir -p dist
CGO_ENABLED=0 GOOS=linux GOARCH="$ARCH" GOARM="$ARM" \
  go build -trimpath -ldflags="-s -w" -o "$OUT" .

ls -lh "$OUT"
file "$OUT" 2>/dev/null || true
