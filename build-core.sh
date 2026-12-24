#!/usr/bin/env bash
# Builds the Go site client into app/libs/rezkacore.aar (arm64 only by default).
set -euo pipefail
cd "$(dirname "$0")/core"
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK directory}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$(ls -d "$ANDROID_HOME"/ndk/* | sort -V | tail -1)}"
export PATH="$PATH:$(go env GOPATH)/bin"
version="$(go list -m -f '{{.Version}}' golang.org/x/mobile)"
command -v gomobile >/dev/null && command -v gobind >/dev/null ||
  go install "golang.org/x/mobile/cmd/gomobile@$version" "golang.org/x/mobile/cmd/gobind@$version"
mkdir -p ../app/libs
gomobile bind -target="${CORE_TARGET:-android/arm64}" -androidapi 26 -javapkg io.github.astralefae.rezka \
  -trimpath -ldflags "-s -w" -o ../app/libs/rezkacore.aar .
