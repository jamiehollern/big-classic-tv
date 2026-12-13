#!/usr/bin/env bash
# Build, install and drive the app on the Fire TV over adb.
#   scripts/tv.sh connect <ip>   remember the device and connect to it
#   scripts/tv.sh info           model, Fire OS version, hardware video decoders
#   scripts/tv.sh run [release]  build + install + launch (debug by default)
#   scripts/tv.sh install|launch|stop|log|key <KEYCODE>
#   MUTE=1 scripts/tv.sh run     launch with the sound off
set -euo pipefail
cd "$(dirname "$0")/.."

: "${JAVA_HOME:=/opt/homebrew/opt/openjdk@21}"
: "${ANDROID_HOME:=/opt/homebrew/share/android-commandlinetools}"
export JAVA_HOME ANDROID_HOME

APP_ID=tv.bigclassic
ACTIVITY=$APP_ID/dev.iptiv.MainActivity
DEVICE_FILE=.device

target() {
  [[ -f $DEVICE_FILE ]] || { echo "No device saved. Run: scripts/tv.sh connect <ip>" >&2; exit 1; }
  local serial; serial="$(cat "$DEVICE_FILE")"
  adb connect "$serial" >/dev/null
  adb -s "$serial" get-state >/dev/null 2>&1 || {
    echo "Can't reach $serial. Check ADB debugging is on and accept the prompt on the TV." >&2; exit 1; }
  echo "$serial"
}

cmd="${1:-run}"; shift || true
case "$cmd" in
  connect)
    ip="${1:?usage: scripts/tv.sh connect <ip>}"
    echo "$ip:5555" > "$DEVICE_FILE"
    adb connect "$ip:5555"
    ;;
  info)
    s="$(target)"
    for p in ro.product.model ro.product.device ro.build.version.name ro.build.version.release ro.build.version.sdk ro.product.cpu.abilist ro.board.platform; do
      printf '%-28s %s\n' "$p" "$(adb -s "$s" shell getprop "$p" | tr -d '\r')"
    done
    echo "--- hardware decoders"
    adb -s "$s" shell 'cat /vendor/etc/media_codecs*.xml 2>/dev/null' | tr -d '\r' \
      | grep -oE '<MediaCodec name="[^"]+" type="[^"]+"' | grep -viE 'encoder|google' \
      | sed -E 's/<MediaCodec name="([^"]+)" type="([^"]+)"/\2  \1/' | sort -u || true
    ;;
  install|run)
    variant="${1:-debug}"
    s="$(target)"
    ./gradlew ":app:assemble$(tr '[:lower:]' '[:upper:]' <<< "${variant:0:1}")${variant:1}" -q
    apk="$(ls -t app/build/outputs/apk/"$variant"/*.apk | head -1)"
    adb -s "$s" install -r "$apk"
    # Compile the release build ahead of time. The Cube (Android 9) cannot use a
    # Baseline Profile from a sideloaded APK, so this is what makes startup fast.
    [[ $variant == release ]] && adb -s "$s" shell cmd package compile -m speed -f "$APP_ID" >/dev/null && echo "Compiled."
    if [[ $cmd == run ]]; then
      adb -s "$s" shell am start -n "$ACTIVITY" ${MUTE:+--ez mute true} >/dev/null && echo "Launched."
    fi
    ;;
  launch) adb -s "$(target)" shell am start -n "$ACTIVITY" ${MUTE:+--ez mute true} ;;
  stop)   adb -s "$(target)" shell am force-stop "$APP_ID" ;;
  log)    s="$(target)"; adb -s "$s" logcat --pid="$(adb -s "$s" shell pidof "$APP_ID" | tr -d '\r')" ;;
  key)    adb -s "$(target)" shell input keyevent "${1:?usage: scripts/tv.sh key KEYCODE_...}" ;;
  *) sed -n '2,7p' "$0"; exit 1 ;;
esac
