#!/usr/bin/env sh
# Builds the DocStudio PC agent for Windows and Linux (64-bit, static).
#
# Usage:
#   sh agent/build.sh [output-dir]
set -eu

cd "$(dirname "$0")"
OUT="${1:-dist}"
mkdir -p "$OUT"

export CGO_ENABLED=0

build() {
    os="$1"
    arch="$2"
    name="$3"
    echo "Building $os/$arch -> $OUT/$name"
    GOOS="$os" GOARCH="$arch" go build -trimpath -ldflags "-s -w" -o "$OUT/$name" ./cmd/docstudio-agent
}

build windows amd64 docstudio-agent-windows-amd64.exe
build linux amd64 docstudio-agent-linux-amd64

echo "Done:"
ls -l "$OUT"
