#!/usr/bin/env bash
# Drives the headless emulator container `gnotes-emu` on the build host (see android/README.md). Thin layer over
# scripts/emu.sh that also copies the APK into the container, since adb inside the container cannot see local files.
#   BUILD_HOST=user@host scripts/ghost-emu.sh install app/build/outputs/apk/debug/app-debug.apk
#   BUILD_HOST=user@host scripts/ghost-emu.sh ui | shot out.png | tap X Y | text WORD | key BACK | launch PKG | adb ...
set -eu
: "${BUILD_HOST:?set BUILD_HOST=user@build-host}"
C=${EMU_CONTAINER:-gnotes-emu}
ADB="/opt/sdkx/platform-tools/adb"
dx() { ssh "$BUILD_HOST" docker exec -i "$C" "$@"; }
export EMU_ADB="ssh $BUILD_HOST docker exec -i $C $ADB"
here=$(dirname "$0")
case "${1:-}" in
  install)
    scp -q "$2" "$BUILD_HOST:/tmp/gn-emu.apk"
    ssh "$BUILD_HOST" docker cp /tmp/gn-emu.apk "$C:/tmp/gn-emu.apk"
    dx $ADB install -r -t -g /tmp/gn-emu.apk ;;
  adb) shift; dx $ADB "$@" ;;
  *) exec "$here/emu.sh" "$@" ;;
esac
