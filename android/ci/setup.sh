#!/usr/bin/env bash
# Idempotent: adds what the pinned CI base image lacks. Run as a CI step and by ci/Dockerfile,
# so Ghost and CI have identical toolchains.
set -euo pipefail

NODE_VERSION=v22.23.5
SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk-linux}}"

# Node is only needed in CI, for JavaScript actions (checkout, upload-artifact).
if ! command -v node >/dev/null 2>&1; then
  curl -fsSL "https://nodejs.org/dist/${NODE_VERSION}/node-${NODE_VERSION}-linux-x64.tar.xz" \
    | tar xJ -C /usr/local --strip-components=1
fi

# compileSdk 37.1 (compose 1.13.0 also needs 37.1; core 1.19.1, lifecycle 2.11.1, navigation 2.10.2, material3 1.5.0 need it); the
# image only ships platform 36.
if [ ! -d "$SDK_ROOT/platforms/android-37.1" ] || [ ! -d "$SDK_ROOT/build-tools/37.0.0" ]; then
  yes | sdkmanager --sdk_root="$SDK_ROOT" "platforms;android-37.1" "build-tools;37.0.0" >/dev/null || [ $? -eq 141 ]
fi

node --version
java -version 2>&1 | head -1
ls "$SDK_ROOT/platforms" "$SDK_ROOT/build-tools"
