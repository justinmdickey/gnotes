#!/usr/bin/env bash
# Start / inspect / stop YOUR OWN headless emulator container on the Docker build host (needs /dev/kvm there).
# NEVER use `pi-emu` or any emulator container you did not start: it may hold the owner's real session.
#   BUILD_HOST=user@host scripts/start-emu-container.sh start     # creates AVD volume, boots, waits for sys.boot_completed (1-3 min)
#   BUILD_HOST=user@host scripts/start-emu-container.sh status
#   BUILD_HOST=user@host scripts/start-emu-container.sh stop      # removes the container AND its AVD volume
# Prerequisites on the build host: a Docker volume holding an Android SDK with emulator, platform-tools and the system image
# (SDK_VOLUME, mounted READ-ONLY at /opt/sdkx) and an image to run it in (EMU_IMAGE; default = newest android-ci:* image, the CI image).
# Env: EMU_CONTAINER (<repo>-emu)  SDK_VOLUME (android-emu-sdk)  AVD_VOLUME (<container>-avd)  EMU_IMAGE  EMU_MEM (7g)
#      EMU_RAM_MB (2560, emulator -memory)  ADB_SERVER_PORT (15037)  EMU_CONSOLE_PORT (15554; adb port = +1)  SYSTEM_IMAGE
# Why each flag: root (a fresh named volume is root-owned; as uid 1000 avdmanager fails silently) - ANDROID_HOME *and*
# ANDROID_SDK_ROOT (the image's own ANDROID_HOME wins otherwise: "Broken AVD system path") - host network + private ports so the
# owner's emulators/adb server are untouched - --memory=7g (5g was OOM-killed) - stale *.lock removed (left after an OOM kill).
set -euo pipefail
: "${BUILD_HOST:?set BUILD_HOST=user@build-host}"
REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
C=${EMU_CONTAINER:-$(basename "$REPO")-emu}
SDK_VOLUME=${SDK_VOLUME:-android-emu-sdk}
AVD_VOLUME=${AVD_VOLUME:-$C-avd}
MEM=${EMU_MEM:-7g}; RAM=${EMU_RAM_MB:-2560}
APORT=${ADB_SERVER_PORT:-15037}; CPORT=${EMU_CONSOLE_PORT:-15554}; EPORT=$((CPORT+1))
SYSIMG=${SYSTEM_IMAGE:-system-images;android-37.0;google_apis;x86_64}
verb=${1:-status}
rsh() { ssh "$BUILD_HOST" bash -s; }
vars() { printf 'C=%q SDKV=%q AVDV=%q MEM=%q RAM=%q APORT=%q CPORT=%q EPORT=%q SYSIMG=%q IMG=%q\n' \
  "$C" "$SDK_VOLUME" "$AVD_VOLUME" "$MEM" "$RAM" "$APORT" "$CPORT" "$EPORT" "$SYSIMG" "${EMU_IMAGE:-}"; }
case "$verb" in
  start)
    { vars; cat <<'REMOTE'
set -e
[ -e /dev/kvm ] || { echo "no /dev/kvm on the build host"; exit 1; }
docker volume inspect "$SDKV" >/dev/null 2>&1 || { echo "SDK volume $SDKV missing (set SDK_VOLUME)"; exit 1; }
[ -n "$IMG" ] || IMG=$(docker images --format '{{.Repository}}:{{.Tag}}' | grep -m1 '^android-ci:' || true)
[ -n "$IMG" ] || { echo "no android-ci:* image; set EMU_IMAGE"; exit 1; }
docker rm -f "$C" >/dev/null 2>&1 || true
docker volume inspect "$AVDV" >/dev/null 2>&1 || docker volume create "$AVDV" >/dev/null
docker run -d --name "$C" --user 0:0 --network host --memory="$MEM" --cpus=4 --device /dev/kvm \
  -e ANDROID_HOME=/opt/sdkx -e ANDROID_SDK_ROOT=/opt/sdkx -e ANDROID_AVD_HOME=/avd -e ANDROID_ADB_SERVER_PORT="$APORT" \
  -v "$SDKV":/opt/sdkx:ro -v "$AVDV":/avd "$IMG" sleep infinity >/dev/null
docker exec -i "$C" bash -s "$SYSIMG" "$RAM" "$CPORT" "$EPORT" <<'INNER'
set -e
SYSIMG=$1; RAM=$2; CPORT=$3; EPORT=$4
export PATH=/opt/sdkx/platform-tools:/opt/sdkx/emulator:/opt/sdkx/cmdline-tools/latest/bin:$PATH
find /avd -name '*.lock' -exec rm -rf {} + 2>/dev/null || true        # stale locks after an OOM kill
[ -d /avd/test37.avd ] || echo no | avdmanager create avd -n test37 -k "$SYSIMG" -d pixel_6 --force >/dev/null
nohup emulator -avd test37 -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -accel on \
  -memory "$RAM" -ports "$CPORT,$EPORT" >/tmp/emulator.log 2>&1 &
for i in $(seq 1 90); do
  [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 5
done
[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] || { tail -20 /tmp/emulator.log; echo "boot timed out"; exit 1; }
for k in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $k 0; done
echo "emulator ready"
INNER
REMOTE
    } | rsh ;;
  status)
    { vars; echo 'docker ps -a --filter name="^$C$" --format "{{.Names}} {{.Status}}"; docker exec -e ANDROID_ADB_SERVER_PORT="$APORT" "$C" /opt/sdkx/platform-tools/adb devices 2>&1 || true'; } | rsh ;;
  stop)
    { vars; echo 'docker rm -f "$C" >/dev/null 2>&1 || true; docker volume rm "$AVDV" >/dev/null 2>&1 || true; echo "removed $C and $AVDV"'; } | rsh ;;
  *) sed -n 2,5p "$0"; exit 2 ;;
esac
