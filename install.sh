#!/usr/bin/env bash
# Installs DepthLauncher on a TV over ADB.
#   ./install.sh 192.168.1.50                    install it next to the launcher you have
#   ./install.sh 192.168.1.50 --home             and make it the Home screen
#   ./install.sh 192.168.1.50 --home --only      and turn off Google TV's own launcher, if Home still opens that one
#   ./install.sh 192.168.1.50 --undo             turn Google TV's own launcher back on
set -euo pipefail
cd "$(dirname "$0")"
APP=io.github.gassanhirra.depthlauncher
STOCK="${STOCK_LAUNCHER:-com.google.android.apps.tv.launcherx}"
[ $# -ge 1 ] || { sed -n '2,6p' "$0"; exit 1; }
TV="$1"; shift
case "$TV" in *:*) ;; *) TV="$TV:5555" ;; esac
adb connect "$TV" >/dev/null
on_tv() { adb -s "$TV" shell "$@"; }

if [ "${1:-}" = "--undo" ]; then
  on_tv pm enable "$STOCK"
  echo "The TV's own launcher is back on. You can now uninstall DepthLauncher."
  exit
fi
APK="${APK:-build/DepthLauncher.apk}"
[ -f "$APK" ] || { echo "No $APK. Run ./build.sh, or download a release and set APK=/path/to/DepthLauncher.apk"; exit 1; }
adb -s "$TV" install -r "$APK"
for option in "$@"; do
  case "$option" in
    --home) on_tv cmd package set-home-activity --user 0 "$APP/.MainActivity" ;;
    --only) on_tv pm disable-user --user 0 "$STOCK" ;;
    *) echo "Unknown option: $option"; exit 1 ;;
  esac
done
echo "Installed."
