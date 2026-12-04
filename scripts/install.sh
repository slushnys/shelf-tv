#!/usr/bin/env bash
# Install Shelf on an Android / Google TV and make it the home screen.
#   ./scripts/install.sh <tv-ip>          install + replace stock launcher
#   ./scripts/install.sh <tv-ip> --undo   restore the stock launcher
set -euo pipefail

IP="${1:?usage: install.sh <tv-ip> [--undo]}"
ADB="${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb"
APK="$(cd "$(dirname "$0")/.." && pwd)/app/build/outputs/apk/release/app-release.apk"
TARGET="$IP:5555"

# Stock launchers / home-screen stubs seen on Sony Bravia (Android TV + Google TV).
STOCK=(
  com.google.android.apps.tv.launcherx      # Google TV home
  com.google.android.tungsten.setupwraith   # Google TV fallback home
  com.google.android.tvlauncher             # Android TV home
  com.google.android.tvrecommendations      # Android TV sponsored rows
)

"$ADB" connect "$TARGET" >/dev/null
echo "If the TV shows 'Allow USB debugging?', tick 'Always allow' and press OK."
"$ADB" -s "$TARGET" wait-for-device
a() { "$ADB" -s "$TARGET" "$@"; }

installed() { a shell pm list packages "$1" | tr -d '\r' | grep -qx "package:$1"; }

DREAM_BACKUP="$(dirname "$0")/.screensaver-$IP.bak"

if [[ "${2:-}" == "--undo" ]]; then
  for p in "${STOCK[@]}"; do installed "$p" && a shell pm enable "$p" >/dev/null && echo "re-enabled $p"; done
  if [[ -f "$DREAM_BACKUP" ]]; then
    a shell settings put secure screensaver_components "$(cat "$DREAM_BACKUP")" && echo "restored screensaver"
  fi
  a shell input keyevent HOME
  exit 0
fi

echo "Device: $(a shell getprop ro.product.model | tr -d '\r') / Android $(a shell getprop ro.build.version.release | tr -d '\r')"
a install -r "$APK"
# Installing (and the forced compile below) kills Shelf; with no home running, Sony's TV app takes over
# and switches to the last HDMI input. Bring Shelf straight back after each.
relaunch() { a shell am start -n dev.shelf.tv/.MainActivity >/dev/null 2>&1 || true; }
relaunch
# Sideloaded apps are only dexopted lazily (up to a day later): compile now so the first cold start is fast.
echo "Compiling ahead-of-time (takes a moment)..."
a shell cmd package compile -m speed -f dev.shelf.tv || echo "WARNING: ahead-of-time compile failed; the app still works, just starts slower at first."
relaunch

for p in "${STOCK[@]}"; do
  if installed "$p"; then a shell pm disable-user --user 0 "$p" >/dev/null && echo "disabled $p"; fi
done

# Screensaver: library artwork (keep the previous one for --undo).
current="$(a shell settings get secure screensaver_components | tr -d '\r')"
if [[ "$current" != dev.shelf.tv/* ]]; then echo "$current" > "$DREAM_BACKUP"; fi
a shell settings put secure screensaver_components dev.shelf.tv/.ShelfDream
a shell settings put secure screensaver_enabled 1
echo "screensaver set to Shelf"

home="$(a shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1 | tr -d '\r')"
echo "Home now resolves to: $home"
a shell input keyevent HOME
[[ "$home" == dev.shelf.tv/* ]] && echo "Done - Shelf is the home screen." || echo "WARNING: home is not Shelf; another launcher may still be enabled."
