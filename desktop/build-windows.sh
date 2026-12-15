#!/usr/bin/env bash
# Builds the single-file Windows executable.
# Intended to run on the Debian build host (or Windows with Rust installed).
set -euo pipefail

cd "$(dirname "$0")"

TARGET="${TARGET:-x86_64-pc-windows-gnu}"

if [[ "$TARGET" == "x86_64-pc-windows-gnu" ]]; then
    if ! command -v x86_64-w64-mingw32-gcc >/dev/null 2>&1; then
        echo "error: mingw-w64 is required (apt install mingw-w64)" >&2
        exit 1
    fi
    if ! rustup target list --installed | grep -qx "$TARGET"; then
        rustup target add "$TARGET"
    fi
fi

cargo build --release --target "$TARGET"

mkdir -p dist
cp "target/$TARGET/release/klyd.exe" "dist/klyd.exe"
ls -lh "dist/klyd.exe"
