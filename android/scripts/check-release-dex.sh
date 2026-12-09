#!/usr/bin/env bash
# Prove R8 kept the classes that are only ever created BY NAME (manifest components, Class.forName, ServiceLoader, work requests).
# Unit tests run unminified and cannot see this; v0.9.0/v0.9.1 of a shipped app crash-looped on a release nobody had minified.
#   check-release-dex.sh <dir-with-release-apk> <seeds.txt> <slash/separated/Class> [more classes...]
# Run it in CI after `assembleRelease`. Needs unzip (or jar) and grep only.
set -eu
APKDIR=$1; SEEDS=$2; shift 2
APK=$(ls "$PWD/$APKDIR"/*.apk 2>/dev/null | head -1 || true)
[ -n "$APK" ] || APK=$(ls "$APKDIR"/*.apk | head -1)
D=$(mktemp -d)
if command -v unzip >/dev/null; then unzip -q -o "$APK" 'classes*.dex' AndroidManifest.xml -d "$D"; else (cd "$D" && jar xf "$APK"); fi
fail=0
for N in "$@"; do
  # 1) the class name survives unobfuscated in the dex (manifest components are looked up by name)
  grep -aqF "$N" "$D"/classes*.dex || { echo "release dex has no $N"; fail=1; continue; }
  # 2) its no-arg constructor is a kept seed (seeds.txt lists "pkg.Class: Class()")
  C=${N//\//.}
  if [ -f "$SEEDS" ] && ! grep -qF "$C: ${C##*.}()" "$SEEDS"; then echo "note: no kept no-arg constructor seed for $C (fine for classes without one, e.g. objects)"; fi
done
# Strings that must survive because code looks them up at run time (endpoints, intent actions, MIME types) can be checked the same way:
#   grep -aqF "api/v1/repos/" "$D"/classes*.dex
# The binary manifest is UTF-16: to grep it, convert the needle: printf 'android.permission.X' | iconv -t UTF-16LE > pat; grep -aqF -f pat "$D/AndroidManifest.xml"
[ "$fail" = 0 ] && echo "release dex keeps all ${#} listed classes" || exit 1
