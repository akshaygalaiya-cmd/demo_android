#!/usr/bin/env bash
# Drives Log on → Review order → Confirm order on a running emulator and saves screenshots.
# Needs the shared orders API on the host (demo_web_app: `npm start`, port 4010) and a booted emulator.
#   scripts/qa-android.sh                # BASE: expects the LWM-ORD-4031 red card
#   EXPECT=success scripts/qa-android.sh # FIX: KID sheet → acknowledge → Order placed (P1)
#   EXPECT=cancel scripts/qa-android.sh  # FIX: KID sheet → Cancel, nothing placed (P2)
#   EXPECT=invalid scripts/qa-android.sh # FIX, API started with DISCLOSURE_TTL_SECONDS=1: inline kid-error (P4)
# Failure reports are always disabled (`--ez disableFailureReports true`).
set -euo pipefail
cd "$(dirname "$0")/.."
ADB="${ANDROID_HOME:-$HOME/android-sdk}/platform-tools/adb"
OUT="${OUT:-artifacts/android}"
EXPECT="${EXPECT:-failure}"
PKG=com.lloyds.wealth.demo
mkdir -p "$OUT"

export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}"
[ "${SKIP_BUILD:-0}" = 1 ] || ./gradlew -q :LloydsWealthApp:assembleDebug
"$ADB" wait-for-device
"$ADB" install -r LloydsWealthApp/build/outputs/apk/debug/LloydsWealthApp-debug.apk >/dev/null
"$ADB" shell am force-stop "$PKG"
"$ADB" shell am start -n "$PKG/.MainActivity" --ez disableFailureReports true >/dev/null

# Taps the centre of the node whose resource-id (Compose testTag) matches $1; waits up to 20 s.
tap() {
  for _ in $(seq 1 40); do
    "$ADB" shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
    local bounds
    bounds=$("$ADB" shell cat /sdcard/ui.xml | grep -o "resource-id=\"$1\"[^>]*bounds=\"[^\"]*\"" | grep -o 'bounds="[^"]*"' | head -1 || true)
    if [ -n "$bounds" ]; then
      read -r x1 y1 x2 y2 <<<"$(echo "$bounds" | grep -o '[0-9]\+' | tr '\n' ' ')"
      "$ADB" shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
      return 0
    fi
    sleep 0.5
  done
  echo "FAIL: $1 not found" >&2
  return 1
}
waitfor() { for _ in $(seq 1 40); do "$ADB" shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true; "$ADB" shell cat /sdcard/ui.xml | grep -q "resource-id=\"$1\"" && return 0; sleep 0.5; done; echo "FAIL: $1 not shown" >&2; return 1; }
shot() { "$ADB" exec-out screencap -p > "$OUT/$1.png"; echo "saved $OUT/$1.png"; }

dump() { "$ADB" shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true; "$ADB" shell cat /sdcard/ui.xml; }
gone() { for _ in $(seq 1 40); do dump | grep -q "resource-id=\"$1\"" || return 0; sleep 0.5; done; echo "FAIL: $1 still shown" >&2; return 1; }
noerror() { if dump | grep -q 'resource-id="order-error"'; then echo "FAIL: red card shown" >&2; return 1; fi; }

tap log-on
waitfor review-order && shot 01-home
dump | grep -o 'text="£1,284,516.20"[^>]*resource-id="total-wealth"' >/dev/null && echo "P5 total wealth £1,284,516.20"
tap review-order
waitfor confirm-order && shot 02-review-order
tap confirm-order
if [ "$EXPECT" = failure ]; then
  waitfor order-error && shot 03-before-failure
  "$ADB" shell cat /sdcard/ui.xml | grep -o 'LWM-ORD-4031 · Ref: [0-9a-f-]*' | head -1
elif [ "$EXPECT" = cancel ]; then
  waitfor kid-sheet && shot 03-kid-sheet
  tap kid-cancel
  gone kid-sheet && noerror && waitfor confirm-order && shot 04-after-cancel
  echo "P2 sheet closed, no red card"
elif [ "$EXPECT" = invalid ]; then
  waitfor kid-sheet && sleep 2
  tap kid-acknowledge
  tap kid-confirm
  waitfor kid-error && noerror && shot 04-kid-error
  dump | grep -q 'checked="true"' && { echo "FAIL: acknowledgement still ticked" >&2; exit 1; }
  echo "P4 inline kid-error, box unticked, no red card"
else
  waitfor kid-sheet && shot 03-kid-sheet
  tap kid-acknowledge
  tap kid-confirm
  waitfor order-placed && shot 04-after-order-placed
  dump | grep -o 'ORD-[0-9]*' | head -1
fi
