#!/usr/bin/env bash
# Thin adb helpers for an emulator you can reach (local `adb`, or a container named by EMU_EXEC, e.g. EMU_EXEC="ssh host docker exec emu-container").
# Usage: emu.sh install <apk> | launch <pkg> | shot <out.png> | ui | tap <x> <y> | text <word> | key BACK | log [pkg] | clear <pkg> | uninstall <pkg>
# Always uninstall a CI-signed build before installing a locally built debug APK: the debug key differs per machine
# (INSTALL_FAILED_UPDATE_INCOMPATIBLE) and uninstalling wipes the app's data and placed widgets.
set -eu
ADB=${EMU_ADB:-${EMU_EXEC:+$EMU_EXEC }adb}
case "${1:-}" in
  install)   $ADB install -r -t -g "$2" ;;            # -g grants runtime permissions (not ACCESS_LOCAL_NETWORK before the manifest declares it)
  launch)    $ADB shell monkey -p "$2" -c android.intent.category.LAUNCHER 1 ;;
  shot)      $ADB exec-out screencap -p > "$2" ;;      # then LOOK at the PNG
  ui)        $ADB shell uiautomator dump /sdcard/ui.xml >/dev/null && $ADB exec-out cat /sdcard/ui.xml ;;  # bounds="[x1,y1][x2,y2]" in pixels; tap the centre
  tap)       $ADB shell input tap "$2" "$3" ;;
  text)      $ADB shell input text "$2" ;;             # no spaces: use %s
  key)       $ADB shell input keyevent "KEYCODE_$2" ;;
  log)       if [ -n "${2:-}" ]; then $ADB logcat -d -t 400 --pid="$($ADB shell pidof "$2" | tr -d '\r')"; else $ADB logcat -d -t 400; fi ;;
  clear)     $ADB shell pm clear "$2" ;;
  uninstall) $ADB uninstall "$2" ;;
  *) sed -n 2,5p "$0"; exit 2 ;;
esac
