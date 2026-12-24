#!/bin/sh
# Builds the GTK client and installs it for you: the binary, and the launcher and icon so it shows in
# GNOME's app grid. Goes in ~/.local unless PREFIX says otherwise. `gtk/install.sh --uninstall` removes it.
set -eu
cd "$(dirname "$0")/.."
prefix="${PREFIX:-$HOME/.local}"
bin="$prefix/bin/gnotes"
apps="$prefix/share/applications"
icons="$prefix/share/icons/hicolor/scalable/apps"
if [ "${1:-}" = "--uninstall" ]; then
  rm -f "$bin" "$apps/com.erisdor.Gnotes.desktop" "$icons/com.erisdor.Gnotes.svg" "$prefix/share/metainfo/com.erisdor.Gnotes.metainfo.xml"
  echo "Removed Gnotes from $prefix"
  exit 0
fi
# The version Preferences shows, from the newest release tag, as a package's own build sets it.
if [ -z "${GNOTES_VERSION:-}" ]; then
  tag="$(git describe --tags --match 'v[0-9]*' 2>/dev/null || true)"
  if [ -n "$tag" ]; then GNOTES_VERSION="${tag#v}"; export GNOTES_VERSION; fi
fi
cargo build --release -p gnotes-gtk
install -Dm755 target/release/gnotes "$bin"
# The full path: a desktop session's PATH often leaves out ~/.local/bin, and would start a packaged
# /usr/bin/gnotes instead.
mkdir -p "$apps"
sed "s|^Exec=gnotes|Exec=$bin|" gtk/data/com.erisdor.Gnotes.desktop >"$apps/com.erisdor.Gnotes.desktop"
install -Dm644 gtk/data/com.erisdor.Gnotes.svg "$icons/com.erisdor.Gnotes.svg"
install -Dm644 gtk/data/com.erisdor.Gnotes.metainfo.xml "$prefix/share/metainfo/com.erisdor.Gnotes.metainfo.xml"
if command -v update-desktop-database >/dev/null; then update-desktop-database "$apps" || true; fi
echo "Installed $bin; Gnotes is in your apps"
